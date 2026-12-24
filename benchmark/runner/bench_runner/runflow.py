"""一次 run 的流程（PROTOCOL.md 第 5、6 節）與 run.json。"""

from __future__ import annotations

import re
import socket
import threading
import time
import traceback
from dataclasses import dataclass, field
from pathlib import Path
from statistics import median
from typing import Callable

from . import VERSION, canary, contract, envcheck, guard, workspace
from .config import Arm, Config
from .output import NdjsonWriter, write_json
from .session import FAILED_REASONS, RunAbort, Session

BUCKET_MS = 5000


@dataclass
class Options:
    """執行環境。命令列只用預設值；其他值是給測試用的，設定檔改不到。"""

    log: Callable[[str], None] = print
    clock_speed: float = 1.0
    timeouts: dict = field(default_factory=dict)  # 覆寫契約的逾時，單位是秒（以 t 計）
    consent_file: str = guard.CONSENT_FILE
    probe_factory: Callable | None = None
    canary_run: Callable = canary.measure
    host_info: Callable | None = None
    lock_path: Path | None = None
    stop_event: threading.Event = field(default_factory=threading.Event)
    force_event: threading.Event = field(default_factory=threading.Event)


@dataclass
class Context:
    """整個比較期間不變的東西。"""

    config: Config
    options: Options
    platform: object
    host: dict
    cpus: dict
    masks: dict
    canary_path: Path

    def probe(self):
        return (self.options.probe_factory or self.platform.Probe)()


@dataclass
class RunSpec:
    arm: Arm
    scenario: dict  # 已解析：params 套用了 variant
    run_id: str
    comparison_id: str
    pair_index: int
    order_in_pair: int
    attempt: int
    variant_index: int
    step_order: list[int]
    world_archive: Path
    world_sha: str
    structure_sha: str
    hashes: dict
    jvm: dict
    run_dir: Path


def resolve_scenario(scenario: dict, variant_index: int) -> dict:
    params = {**scenario["params"], **scenario["variants"][variant_index]}
    return {**scenario, "params": params, "variants": [{}]}


def preflight(context: Context) -> dict:
    """開跑前量背景 CPU 與可用記憶體。回傳未通過的檢查（名稱 → check）。"""
    limits = context.config.preflight
    probe = context.probe()
    try:
        percents = []
        for _ in range(max(1, limits["cpuSampleSeconds"])):
            if limits["cpuSampleSeconds"]:
                time.sleep(1)
            system = probe.sample()
            percents.append(system["cpuTotalPct"])
    finally:
        probe.close()
    failed = {}
    cpu = median(percents)
    if cpu > limits["maxCpuMedianPct"]:
        failed["backgroundCpuMedianPct"] = envcheck.check("backgroundCpuMedianPct", cpu, limits["maxCpuMedianPct"])
    memory = (
        (system["availableMb"], limits["minAvailableMb"]),
        (system["commitAvailableMb"], limits["minCommitMb"]),
    )
    for value, minimum in memory:
        if value is not None and value < minimum:
            failed["availableMemoryMinMb"] = envcheck.check("availableMemoryMinMb", value, minimum)
            break
    return failed


def port_in_use(port: int) -> bool:
    with socket.socket() as probe:
        # 有人在聽的話幾毫秒就接得通；Windows 上被拒絕的連線會一直重試到逾時
        probe.settimeout(0.1)
        if probe.connect_ex(("127.0.0.1", port)) == 0:
            return True
    with socket.socket() as server:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            server.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        else:
            server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            server.bind(("127.0.0.1", port))
        except OSError:
            return True
    return False


def jvm_arguments(context: Context, arm: Arm, run_dir: Path, run_id: str, t0: int) -> list[str]:
    places = {"{runDir}": str(run_dir), "{serverDir}": str(context.config.server_dir), "{configDir}": str(arm.config_dir)}
    args = []
    for arg in arm.jvm_args:
        for key, value in places.items():
            arg = arg.replace(key, value)
        args.append(arg)
    if context.cpus["server"] and not any(a.startswith("-XX:ActiveProcessorCount=") for a in args):
        args.append(f"-XX:ActiveProcessorCount={len(context.cpus['server'])}")
    return args + [
        f"-Dbench.runDir={run_dir}",
        f"-Dbench.runId={run_id}",
        f"-Dbench.t0UnixMs={t0}",
        # console 要從一般的 stdin 讀指令，輸出不能帶色碼
        "-Dterminal.jline=false",
        "-Dterminal.ansi=false",
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
    ]


def recorded_arguments(sanitizer, args: list[str]) -> list[str]:
    """寫進 run.json 的參數。家目錄與 run 目錄用代號，其他絕對路徑只留檔名。"""
    drive = re.compile(r"[A-Za-z]:[\\/]+(?:[^\\/\"',;=]+[\\/]+)*")
    posix = re.compile(r"(?<=[=:\"])/(?:[^/\"',;:=]+/)+")
    return [posix.sub("", drive.sub("", sanitizer.text(a))) for a in args]


class Run:
    def __init__(self, context: Context, spec: RunSpec):
        self.context = context
        self.spec = spec
        self.config = context.config
        spec.run_dir.mkdir(parents=True)
        self.session = Session(spec.run_dir, context.options, context.platform, context.cpus)
        self.params = spec.scenario["params"]
        self.steps = [
            {
                "step": index,
                "params": spec.scenario["steps"][source],
                "status": "skipped",
                "settled": None,
                "settleSeconds": None,
                "measureStartT": None,
                "measureEndT": None,
                "precheck": [],
                "postcheck": [],
            }
            for index, source in enumerate(spec.step_order)
        ]
        self.windows: list[tuple[int, int]] = []
        self.moves: list[float] = []
        self.jvm_args = jvm_arguments(context, spec.arm, spec.run_dir, spec.run_id, self.session.clock.t0_unix_ms)
        self.sampler: envcheck.Sampler | None = None
        self.os_writer: NdjsonWriter | None = None
        self.completed = False
        self.blocked = False
        self.reasons: list[str] = []

    # ------------------------------------------------------------ 流程

    def execute(self) -> str:
        session, spec = self.session, self.spec
        write_json(spec.run_dir / "scenario.json", spec.scenario, session.sanitizer)
        failed_checks: dict = {}
        base = None
        canaries = []
        probe = None
        if warning := self.context.platform.cpu_accuracy_warning():
            session.note(f"警告：{warning}")
        try:
            try:
                failed_checks = preflight(self.context)
                if failed_checks:
                    self.blocked = True
                    for code in envcheck.failed_reasons(failed_checks):
                        session.add_reason(code, "開跑前檢查未通過，不啟動伺服器")
                    raise RunAbort
                probe = self.context.probe()
                base = self._canary_baseline()
                canaries.append(self._canary())
                self._flow(probe)
                self.completed = True
            except RunAbort:
                pass
            except guard.SetupError as error:
                # 重跑也是一樣的結果，比較要停下來
                self.blocked = True
                session.add_reason("harness_error", str(error))
            except Exception:
                session.add_reason("harness_error", traceback.format_exc())
            finally:
                self._shutdown()
            if canaries:
                canaries.append(self._canary())
        except Exception:
            session.add_reason("harness_error", traceback.format_exc())
        finally:
            session.close()
            if probe:
                probe.close()
        drift = canary.drift_pct(base, canaries) if base and canaries else None
        return self._write_run(failed_checks, drift)

    def build_world(self) -> str | None:
        """製作黃金世界：啟動、build、metrics.close、關閉伺服器。成功回傳 structureSha256。"""
        session = self.session
        write_json(self.spec.run_dir / "scenario.json", self.spec.scenario, session.sanitizer)
        structure = None
        try:
            try:
                self.prepare_server()
                self.start_server()
                session.checkpoint()
                structure = session.call("scenario", "build")["structureSha256"]
                session.call("metrics", "close")
                self.completed = True
            except RunAbort:
                pass
            except guard.SetupError as error:
                session.add_reason("harness_error", str(error))
            except Exception:
                session.add_reason("harness_error", traceback.format_exc())
            finally:
                self._shutdown()
        finally:
            session.close()
        return None if session.reasons else structure

    def _canary_baseline(self) -> dict:
        with self.context.platform.pinned(self.context.cpus["server"]):
            return canary.baseline(
                self.context.canary_path, self.config.canary, self.context.host["cpu"], self.context.options.canary_run
            )

    def _canary(self) -> dict:
        with self.context.platform.pinned(self.context.cpus["server"]):
            return self.context.options.canary_run(self.config.canary)

    def prepare_server(self) -> int:
        """檢查同意紀錄與設定、還原伺服器資料夾，回傳 port。"""
        config, spec, options = self.config, self.spec, self.context.options
        guard.check_consent(config.server_dir, options.consent_file)
        port = guard.check_server_config(spec.arm.config_dir, self.params["distance"])
        guard.check_tick_threads(spec.arm.config_dir, spec.arm.server_kind, spec.arm.tick_threads)
        guard.check_spark(spec.arm.config_dir)
        if port_in_use(port):
            raise guard.SetupError(f"127.0.0.1:{port} 已經有程序在使用，不啟動")
        workspace.claim(config.server_dir, options.consent_file)
        workspace.restore(
            config.server_dir,
            spec.arm.config_dir,
            spec.world_archive,
            [config.scenario_plugin, config.metrics_plugin],
            options.consent_file,
        )
        return port

    def start_server(self) -> None:
        arm = self.spec.arm
        argv = [*arm.java, *self.jvm_args, "-jar", str(arm.jar), "nogui"]
        session = self.session
        session.check_alive()
        session.launch_server(argv, self.config.server_dir)
        ready = self.context.options.timeouts.get("serverReady", session.machine["processes"]["serverReadySeconds"])
        session.wait_for(lambda: {"scenario", "metrics"} <= set(session.ready), ready, "兩個外掛的 ready")
        event = session.ready["scenario"]
        expected = (self.spec.scenario["id"], self.spec.scenario["version"], arm.server_kind)
        actual = (event["scenarioId"], event["scenarioVersion"], event["serverKind"])
        if actual != expected:
            session.add_reason("harness_error", f"外掛回報 {actual}，預期 {expected}")
            raise RunAbort

    def _flow(self, probe) -> None:
        session, spec = self.session, self.spec
        port = self.prepare_server()
        workspace.copy_config(spec.arm.config_dir, spec.run_dir / "config", session.sanitizer)
        self.start_server()

        self.os_writer = NdjsonWriter(spec.run_dir / "os.ndjson", session.sanitizer)
        self.sampler = envcheck.Sampler(
            probe, session.clock, self.os_writer, lambda: session.server, lambda: session.loadgen,
            self.context.platform.self_cpu_seconds,
        )
        self.sampler.start()

        session.checkpoint()
        session.call("scenario", "prepare", structureSha256=spec.structure_sha)
        session.checkpoint()
        self._start_loadgen(port)

        timing = spec.scenario["timing"]
        for record, source in zip(self.steps, spec.step_order):
            index = record["step"]
            session.checkpoint()
            record["status"] = "aborted"
            session.call("scenario", "step", step=index, scenarioStep=source)
            session.checkpoint()
            self._settle(record, timing["warmup" if index == 0 else "settle"])
            session.checkpoint()
            checked = session.call("scenario", "check", step=index)
            record["precheck"] = checked["checks"]
            if not checked["pass"]:
                session.add_reason("precheck_failed", f"step {index}")
            session.checkpoint()
            self._measure(record, timing["measureSeconds"])

        session.checkpoint()
        session.call("scenario", "finish")
        session.call("loadgen", "leave")
        session.call("loadgen", "quit")
        session.stop_loadgen()
        session.call("metrics", "close")

    def _start_loadgen(self, port: int) -> None:
        session, spec = self.session, self.spec
        argv = [
            *self.config.loadgen_command,
            "--host", "127.0.0.1",
            "--port", str(port),
            "--run-dir", str(spec.run_dir),
            "--run-id", spec.run_id,
            "--t0-unix-ms", str(session.clock.t0_unix_ms),
        ]
        session.launch_loadgen(argv, spec.run_dir)
        ready = self.context.options.timeouts.get("loadgenReady", session.machine["processes"]["loadgenReadySeconds"])
        session.wait_for(lambda: "loadgen" in session.ready, ready, "loadgen 的 ready")
        count = sum(g["players"] for g in self.params["groups"])
        interval = self.config.join_interval_ms
        session.call(
            "loadgen",
            "join",
            # 逾時從最後一個 bot 預定連線的時間起算
            timeout_base=session.clock.now() + (count - 1) * interval,
            count=count,
            intervalMs=interval,
            viewDistance=self.params["distance"]["viewDistance"],
        )
        session.call("loadgen", "path", movement=self.params["movement"])

    def _settle(self, record: dict, window: dict) -> None:
        session, index = self.session, record["step"]
        first = len(session.samples)
        session.call("metrics", "watch", step=index, windowSeconds=window["windowSeconds"])
        start = session.clock.now()
        earliest = start + window["minSeconds"] * 1000
        latest = start + window["maxSeconds"] * 1000
        while True:
            session.drain()
            now = session.clock.now()
            recent = [s for s in session.samples[first:] if s["step"] == index][-3:]
            settled = now >= earliest and is_stable(recent)
            if settled or now >= latest:
                break
            session.tick(earliest if now < earliest else latest)
        record["settled"] = settled
        record["settleSeconds"] = round((now - start) / 1000, 3)
        if not settled and index == 0:
            session.add_reason("warmup_unstable", f"超過 {window['maxSeconds']} 秒仍不穩定")

    def _measure(self, record: dict, seconds: int) -> None:
        session = self.session
        start = session.clock.now() + session.machine["leadTimeMs"]
        end = start + seconds * 1000
        record["measureStartT"], record["measureEndT"] = start, end
        self.windows.append((start, end))
        fields = {
            "step": record["step"],
            "measureStartT": start,
            "buckets": seconds * 1000 // BUCKET_MS,
            "bucketMs": BUCKET_MS,
        }
        metrics, scenario, loadgen = pendings = [
            session.send(name, "measure", timeout_base=end, **fields) for name in ("metrics", "scenario", "loadgen")
        ]
        session.await_replies(pendings)
        record["status"] = "measured"
        record["postcheck"] = scenario.reply["checks"]
        self.moves.append(loadgen.reply["minMovesPerSec"])
        if not scenario.reply["pass"]:
            session.add_reason("postcheck_failed", f"step {record['step']}")
        session.wait_until(end)

    # ------------------------------------------------------------ 收尾

    def _shutdown(self) -> None:
        session = self.session
        session.shutting_down = True
        try:
            session.drain()
            if session.server is not None and session.server.exited() and not session.stop_sent:
                session.add_reason("server_crash", f"結束代碼 {session.server.proc.returncode}")
            if not self.completed:
                session.abort_components()
                session.stop_loadgen()
            session.stop_server()
            session.drain()
        finally:
            if self.sampler:
                self.sampler.stop()
                if self.sampler.error:
                    session.add_reason("harness_error", f"系統取樣失敗：{self.sampler.error}")
            if self.os_writer:
                self.os_writer.close()

    def _write_run(self, failed_checks: dict, drift: float | None) -> str:
        spec, context, session = self.spec, self.context, self.session
        arm, scenario, params = spec.arm, spec.scenario, self.params
        samples = self.sampler.samples if self.sampler else []
        joined = session.components["loadgen"].seq > 0
        checks = envcheck.evaluate(
            samples,
            self.windows,
            context.host["logicalCores"],
            self.moves,
            session.client_errors if joined else None,
            drift,
        )
        checks.update(failed_checks)
        reasons = self.reasons = list(dict.fromkeys(session.reasons + envcheck.failed_reasons(checks)))
        status = "failed" if set(reasons) & set(FAILED_REASONS) else "invalid" if reasons else "valid"

        first, groups = 0, []
        for group in params["groups"]:
            groups.append({"name": group["name"], "firstBot": first, "count": group["players"]})
            first += group["players"]
        metrics, loadgen = session.ready.get("metrics"), session.ready.get("loadgen")
        document = {
            "schemaVersion": contract.SCHEMA_VERSION,
            "runId": spec.run_id,
            "comparisonId": spec.comparison_id,
            "arm": arm.arm,
            "pairIndex": spec.pair_index,
            "orderInPair": spec.order_in_pair,
            "attempt": spec.attempt,
            "startedAtUtc": session.clock.utc(),
            "scenario": {
                "id": scenario["id"],
                "version": scenario["version"],
                "seed": scenario["seed"],
                "variantIndex": spec.variant_index,
                "params": params,
                "worldSha256": spec.world_sha,
            },
            "server": {
                "kind": arm.server_kind,
                "mcVersion": arm.mc_version,
                "commit": arm.commit,
                "dirty": arm.dirty,
                "jarSha256": spec.hashes["jar"],
                "viewDistance": params["distance"]["viewDistance"],
                "simulationDistance": params["distance"]["simulationDistance"],
                "tickThreads": arm.tick_threads,
                "scheduler": arm.scheduler,
                "gridExponent": arm.grid_exponent,
                "configSha256": spec.hashes["config"],
                "worlds": metrics["worlds"] if metrics else ["minecraft:overworld"],
            },
            "jvm": {
                **spec.jvm,
                "args": recorded_arguments(session.sanitizer, self.jvm_args),
                "gc": arm.gc,
                "heapMaxMb": arm.heap_mb,
            },
            "load": {
                "kind": "protocol-client",
                "version": loadgen["version"] if loadgen else "unknown",
                "bots": first,
                "protocol": loadgen["protocol"] if loadgen else self.config.loadgen_protocol,
                "groups": groups,
            },
            "harness": {
                "runnerVersion": VERSION,
                "scenarioPluginSha256": spec.hashes["scenarioPlugin"],
                "metricsPluginSha256": spec.hashes["metricsPlugin"],
                "loadgenSha256": spec.hashes["loadgen"],
            },
            "hardware": {
                "cpu": context.host["cpu"],
                "physicalCores": context.host["physicalCores"],
                "logicalCores": context.host["logicalCores"],
                "ramMb": context.host["ramMb"],
                "serverAffinityMask": context.masks["server"],
                "loadgenAffinityMask": context.masks["loadgen"],
            },
            "os": {
                "name": context.host["osName"],
                "build": context.host["osBuild"],
                "powerPlan": context.host["powerPlan"],
                "defenderExcluded": context.host["defenderExcluded"],
            },
            "timing": {
                "t0UnixMs": session.clock.t0_unix_ms,
                "warmupSeconds": self.steps[0]["settleSeconds"],
                "measureSeconds": scenario["timing"]["measureSeconds"],
                "bucketSeconds": scenario["timing"]["bucketSeconds"],
            },
            "steps": self.steps,
            "validity": {"status": status, "reasons": reasons, "checks": checks},
        }
        if errors := contract.schema_errors("run", document):
            context.options.log(f"警告：run.json 不符合 schema：{errors[0]}")
        write_json(spec.run_dir / "run.json", document, session.sanitizer)
        return status


def is_stable(samples: list[dict]) -> bool:
    if len(samples) < 3 or len({s["regionCount"] for s in samples}) != 1:
        return False
    chunks = [s["chunks"] for s in samples]
    mspt = [s["msptMedianMax"] for s in samples]
    if max(chunks) - min(chunks) > max(chunks) * 0.01 or any(v is None for v in mspt):
        return False
    return max(mspt) - min(mspt) <= max(median(mspt) * 0.05, 1.0)
