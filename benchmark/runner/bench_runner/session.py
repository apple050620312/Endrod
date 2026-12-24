"""一次伺服器啟動到停止：程序、事件、指令收發、中止與關閉伺服器。"""

from __future__ import annotations

import json
import queue
import re
import threading
import time
from pathlib import Path

from . import contract
from .clock import Clock
from .guard import child_environment
from .output import NdjsonWriter, Sanitizer, TextLog
from .process import Child
from .protocol import Component, Pending, ProtocolViolation

FAILED_REASONS = ("server_crash", "server_hang", "server_exception", "bot_kicked")
BENCH_LINE = re.compile(r"(?:^|\s)BENCH (\{.*\})\s*$")
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
LOG_HEADER = re.compile(r"^(?:\[[^\]]*\] )?\[[^\]]*?(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\]:? ?(.*)$")
STACK_FRAME = re.compile(r"^\s*at [^\s()]+\([^()]*\)")
TRACE_TEXT = re.compile(r"^(\s*at |\s*\.\.\. \d+ |\s*Caused by: |\s*Suppressed: |[\w.$]+(Exception|Error)\b)")
TEST_PLUGIN = re.compile(r"^\[bench-?(scenario|metrics)\]", re.IGNORECASE)


class RunAbort(Exception):
    """這次 run 不能繼續，原因已經記在 reasons。"""


class ExceptionDetector:
    """找「ERROR 或 FATAL 附帶 stack trace，且不是測試外掛記錄的」訊息，一則只回報一次。"""

    def __init__(self):
        self._error: str | None = None

    def feed(self, line: str) -> str | None:
        header = LOG_HEADER.match(line)
        body = header[2] if header else line
        if header:
            severe = header[1] in ("ERROR", "FATAL")
            if not TRACE_TEXT.match(body):
                # 新的一則訊息；空字串代表「是錯誤但不用管」
                self._error = ("" if TEST_PLUGIN.match(body) else line) if severe else None
            elif severe and self._error is None:
                self._error = line
        if self._error and STACK_FRAME.match(body):
            found, self._error = self._error, ""
            return found
        return None


class Session:
    def __init__(self, run_dir: Path, options, platform, cpus: dict):
        self.run_dir = Path(run_dir)
        self.options = options
        self.platform = platform
        self.cpus = cpus
        self.clock = Clock(options.clock_speed)
        self.sanitizer = Sanitizer(self.run_dir)
        self.machine = contract.state_machine()
        self.components = {n: Component(n, s) for n, s in self.machine["components"].items()}
        self.server: Child | None = None
        self.loadgen: Child | None = None
        self.reasons: list[str] = []
        self.ready: dict = {}
        self.samples: list[dict] = []
        self.client_errors = 0
        self.broken = False
        self.shutting_down = False
        self.stop_sent = False
        self.events: queue.Queue = queue.Queue()
        self.server_log = TextLog(self.run_dir / "server.log", self.sanitizer)
        self.runner_log = TextLog(self.run_dir / "runner.log", self.sanitizer)
        self._control: NdjsonWriter | None = None
        self._last_t = 0
        self._detector = ExceptionDetector()
        self._detector_lock = threading.Lock()
        self._exit_seen: dict = {}

    # ------------------------------------------------------------ 記錄

    def note(self, text: str) -> None:
        self.runner_log.write(f"[{self.clock.now()}] {text}")
        self.options.log(self.sanitizer.text(text))

    def add_reason(self, code: str, detail: str | None = None) -> None:
        if code not in self.reasons:
            self.reasons.append(code)
        self.note(f"{code}：{detail}" if detail else code)

    def _record(self, channel: str, direction: str, msg: dict) -> None:
        if self._control is None:
            self._control = NdjsonWriter(self.run_dir / "control.ndjson", self.sanitizer)
        self._last_t = max(self._last_t, self.clock.now())
        self._control.write({"t": self._last_t, "ch": channel, "dir": direction, "msg": msg})

    # ------------------------------------------------------------ 啟動

    def _spawn(self, argv, cwd, cpus, on_stdout, on_stderr) -> Child:
        tree = self.platform.spawn(argv, str(cwd), child_environment(), cpus)
        return Child(tree, on_stdout, on_stderr)

    def launch_server(self, argv: list[str], cwd: Path) -> None:
        self.server = self._spawn(argv, cwd, self.cpus["server"], self._server_line, self._server_line)

    def launch_loadgen(self, argv: list[str], cwd: Path) -> None:
        self.loadgen = self._spawn(
            argv,
            cwd,
            self.cpus["loadgen"],
            lambda line: self.events.put(("loadgen", line)),
            lambda line: self.runner_log.write(f"loadgen stderr: {line}"),
        )

    def _server_line(self, line: str) -> None:
        line = ANSI.sub("", line)
        self.server_log.write(line)
        if match := BENCH_LINE.search(line):
            self.events.put(("server", match[1]))
        with self._detector_lock:
            found = self._detector.feed(line)
        if found:
            self.events.put(("exception", found))

    # ------------------------------------------------------------ 事件

    def pump(self, timeout: float = 0.0) -> bool:
        try:
            source, text = self.events.get(timeout=timeout) if timeout > 0 else self.events.get_nowait()
        except queue.Empty:
            return False
        if source == "exception":
            self.add_reason("server_exception", text[:300])
        elif text.strip():
            self._receive(source, text)
        return True

    def drain(self) -> None:
        # 只處理目前排隊的量，狂吐訊息的元件不會讓這裡停不下來
        for _ in range(self.events.qsize()):
            if not self.pump():
                break

    def _bad(self, detail: str) -> None:
        self.broken = True
        self.add_reason("harness_error", detail)

    def _receive(self, source: str, text: str) -> None:
        try:
            msg = contract.strict_loads(text)
            if not isinstance(msg, dict):
                raise ValueError("不是 JSON 物件")
        except ValueError:
            return self._bad(f"{source} 的輸出無法解析：{text[:200]!r}")
        channel = "loadgen" if source == "loadgen" else msg.get("src")
        if source == "server" and channel not in ("scenario", "metrics"):
            return self._bad(f"BENCH 事件的 src 不對：{text[:200]!r}")
        if errors := contract.schema_errors(f"{channel}-event", msg):
            return self._bad(f"{channel} 事件不符合 schema：{errors[0]}；{text[:200]}")
        if self.components[channel].in_flight(msg):
            self.runner_log.write(f"中止途中收到、不列入紀錄：{text}")
            return
        self._record(channel, "evt", msg)
        try:
            kind, pending = self.components[channel].handle(msg)
        except ProtocolViolation as violation:
            return self._bad(str(violation))
        if kind == "ready":
            self.ready[channel] = msg
        elif kind == "sample":
            self.samples.append(msg)
        elif kind == "fatal":
            self._bad(f"{channel} fatal：{msg['code']} {msg['message']}")
        elif kind == "player_left":
            cause = msg["cause"]
            if cause == "client_error":
                self.client_errors += 1
                self.add_reason("bot_disconnect_client", f"{msg['player']} {msg['detail']}")
            else:
                self.add_reason("bot_kicked", f"{msg['player']} {cause} {msg['detail']}")
        elif kind == "error" and not (pending.preempted and msg["code"] == "aborted"):
            self.broken = True
            code = "harness_timeout" if msg["code"] == "start_in_past" else "harness_error"
            self.add_reason(code, f"{channel}.{pending.cmd} 回覆 {msg['code']}：{msg['message']}")

    # ------------------------------------------------------------ 等待

    def _gone(self, child: Child | None) -> bool:
        """程序結束而且輸出讀完了。子程序佔住管線時最多再等 2 秒。"""
        if child is None or not child.exited():
            return False
        seen = self._exit_seen.setdefault(child, time.monotonic())
        return child.drained() or time.monotonic() - seen > 2

    def check_alive(self) -> None:
        if self.options.stop_event.is_set():
            self.add_reason("harness_error", "使用者中斷")
            raise RunAbort
        if self._gone(self.server):
            self.drain()
            self.note(f"伺服器程序結束，結束代碼 {self.server.proc.returncode}")
            raise RunAbort
        if self._gone(self.loadgen):
            self.drain()
            if self.components["loadgen"].state != "EXITED":
                # 契約靠這一行判斷對話為什麼收不了尾（PROTOCOL.md 第 7 節），不可以改寫
                self.add_reason("harness_error", f"loadgen 提早結束，結束代碼 {self.loadgen.proc.returncode}")
                raise RunAbort

    def tick(self, deadline: int) -> None:
        """處理最多一則事件，最晚到 deadline。"""
        self.drain()
        self.check_alive()
        if self.broken:
            raise RunAbort
        remaining = self.clock.real_seconds(deadline - self.clock.now())
        if remaining > 0:
            self.pump(min(remaining, 0.02))

    def checkpoint(self) -> None:
        """步驟之間呼叫：已經確定不是 valid 的 run 不用再往下做。"""
        self.drain()
        self.check_alive()
        if self.reasons:
            raise RunAbort

    def wait_until(self, t: int) -> None:
        while self.clock.now() < t:
            self.tick(t)

    def wait_for(self, condition, seconds: float, what: str) -> None:
        deadline = self.clock.now() + int(seconds * 1000)
        while not condition():
            if self.clock.now() >= deadline:
                self.drain()
                if condition():
                    return
                self.add_reason("harness_timeout", f"等待 {what} 超過 {seconds} 秒")
                raise RunAbort
            self.tick(deadline)

    # ------------------------------------------------------------ 指令

    def child_of(self, component: str) -> Child | None:
        return self.loadgen if component == "loadgen" else self.server

    def send(self, component: str, cmd: str, timeout_base: int | None = None, **fields) -> Pending:
        self.drain()
        try:
            msg, pending = self.components[component].command(
                cmd, fields, self.clock.now(), timeout_base, self.options.timeouts
            )
        except ProtocolViolation as violation:
            self._bad(str(violation))
            raise RunAbort from violation
        if errors := contract.schema_errors(f"{component}-command", msg):
            self._bad(f"runner 產生的指令不符合 schema：{errors[0]}")
            raise RunAbort
        self._record(component, "cmd", msg)
        text = json.dumps(msg, separators=(",", ":"), allow_nan=False)
        self.child_of(component).send(text if component == "loadgen" else f"bench-{component} {text}")
        return pending

    def await_replies(self, pendings: list[Pending]) -> None:
        while not all(p.reply for p in pendings):
            # 回覆 error 的指令也算結束了，但不會有 reply
            if self.broken or any(p.error for p in pendings):
                raise RunAbort
            now = self.clock.now()
            late = [
                p for p in pendings
                if not p.done and now >= min(p.deadline, p.ack_deadline or p.deadline)
            ]
            if late:
                self.drain()
                if any(not p.done for p in late):
                    self.add_reason("harness_timeout", "指令沒有在時限內回覆：" + "、".join(p.cmd for p in late))
                    raise RunAbort
                continue
            self.tick(min(min(p.deadline, p.ack_deadline or p.deadline) for p in pendings if not p.done))
        self.drain()

    def call(self, component: str, cmd: str, **fields) -> dict:
        pending = self.send(component, cmd, **fields)
        self.await_replies([pending])
        return pending.reply

    # ------------------------------------------------------------ 收尾

    def _seconds(self, name: str) -> float:
        return self.options.timeouts.get(name, self.machine["processes"][f"{name}Seconds"])

    def _wait_exit(self, child: Child, seconds: float) -> bool:
        deadline = self.clock.now() + int(seconds * 1000)
        while not child.exited():
            if self.clock.now() >= deadline or self.options.force_event.is_set():
                return False
            self.pump(0.02)
        return True

    def abort_components(self) -> None:
        """對還在跑的元件送 abort／quit／close，等到回覆、程序結束或逾時。"""
        waiting = []
        for component, cmd in (("scenario", "abort"), ("loadgen", "quit"), ("metrics", "close")):
            child, state = self.child_of(component), self.components[component]
            if child is None or child.exited() or not state.can(cmd):
                continue
            existing = [p for p in state.pending if p.cmd == cmd]
            waiting.append((child, existing[0] if existing else self.send(component, cmd)))
        while not self.options.force_event.is_set():
            self.drain()
            now = self.clock.now()
            if all(p.done or now >= p.deadline or self._gone(child) for child, p in waiting):
                break
            self.pump(0.02)

    def stop_loadgen(self) -> None:
        if self.loadgen is None:
            return
        self.loadgen.close_stdin()
        seconds = self._seconds("loadgenExit")
        if not self._wait_exit(self.loadgen, seconds):
            self.note(f"loadgen 在 {seconds} 秒內沒有結束，強制結束")
            self.loadgen.kill()

    def stop_server(self) -> None:
        if self.server is None:
            return
        self.drain()
        if self.server.exited():
            if not self.stop_sent:
                self.add_reason("server_crash", f"結束代碼 {self.server.proc.returncode}")
            return
        self.server.send("stop")
        self.stop_sent = True
        seconds = self._seconds("serverStop")
        if not self._wait_exit(self.server, seconds):
            self.add_reason("server_hang", f"stop 之後 {seconds} 秒仍未結束")
            self.server.kill()

    def close(self) -> None:
        """結束自己啟動的全部程序。可以重複呼叫。"""
        for child in (self.server, self.loadgen):
            if child is not None:
                child.close()
        self.drain()
        if self._control is not None:
            self._control.close()
        self.server_log.close()
        self.runner_log.close()
