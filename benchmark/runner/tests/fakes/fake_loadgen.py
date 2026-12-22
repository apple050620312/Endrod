"""假 loadgen：stdin 收指令、stdout 送事件。"""

import json
import os
import sys
import threading
import time
from pathlib import Path

from common import Clock, Options, append, compact, emit


class Loadgen:
    def __init__(self, options):
        self.options = options
        values = dict(zip(options.rest[::2], options.rest[1::2]))
        if values["--host"] != "127.0.0.1":
            raise SystemExit(2)
        self.run_dir = Path(values["--run-dir"])
        self.clock = Clock(int(values["--t0-unix-ms"]), options.speed)
        self.bots = []
        self.outstanding = {}
        self.frozen = False
        self.exit_code = 0

    def send(self, event, **fields):
        emit(compact({"src": "loadgen", "event": event, "t": self.clock.t(), **fields}))

    def error(self, seq, code, recoverable=False):
        self.outstanding.pop(seq, None)
        self.send("error", seq=seq, code=code, message="injected", recoverable=recoverable)

    def reply(self, seq, event, **fields):
        self.outstanding.pop(seq, None)
        self.send(event, seq=seq, **fields)

    def run(self):
        options = self.options
        options.record_pid("loadgen")
        sys.stderr.write(f"loadgen starting in {Path.home() / 'loadgen'}\n")
        sys.stderr.flush()
        if options.has("exit-at-start", "loadgen"):
            raise SystemExit(2)
        if options.has("garbage-ready", "loadgen"):
            emit("Hello, this is not JSON")
        elif not options.has("no-ready", "loadgen"):
            self.send("ready", version="0.1.0", protocol=777)
        for line in sys.stdin:
            self.handle(json.loads(line))
        if options.has("no-exit", "loadgen") or self.frozen:
            time.sleep(60)

    def handle(self, command):
        if self.frozen:
            return
        seq, cmd = command["seq"], command["cmd"]
        target = f"loadgen.{cmd}"
        options = self.options
        if options.has("crash", target):
            os._exit(3)
        if options.has("freeze", target):
            self.frozen = True
            return
        cancel = threading.Event()
        if cmd == "quit":
            for old, event in list(self.outstanding.items()):
                event.set()
                self.error(old, "aborted", recoverable=True)
        self.outstanding[seq] = cancel
        if options.has("hang", target):
            return
        if options.has("error", target):
            return self.error(seq, "join_failed")
        if options.has("fatal", target):
            self.exit_code = 2
            return self.send("fatal", code="internal", message="injected")
        if options.has("garbage", target):
            return emit("\x00\xff garbage {{{")
        getattr(self, f"on_{cmd}")(command, cancel)

    def line(self, **fields):
        append(self.run_dir / "loadgen.ndjson", [{"t": self.clock.t(), **fields}])

    def on_join(self, command, cancel):
        for index in range(command["count"]):
            name = f"b{index:04d}"
            self.bots.append(name)
            self.line(type="join", player=name, joinMs=1.0)
            self.send("joined", player=name)
        self.reply(command["seq"], "bots_ready", count=command["count"])

    def on_path(self, command, cancel):
        self.reply(command["seq"], "path_set")

    def leave_event(self, cause):
        name = self.bots.pop()
        self.line(type="leave", player=name, cause=cause, detail="injected")
        self.send("player_left", player=name, cause=cause, detail="injected")

    def on_measure(self, command, cancel):
        seq, step = command["seq"], command["step"]
        self.send("measuring", seq=seq, step=step)

        def work():
            start = command["measureStartT"]
            end = start + command["buckets"] * command["bucketMs"]
            if cancel.wait(self.clock.seconds(start - self.clock.t())):
                return
            for fault, cause in (("kick", "kicked"), ("drop", "connection_lost"), ("client-error", "client_error")):
                if self.options.has(fault, "loadgen"):
                    self.leave_event(cause)
            if cancel.wait(self.clock.seconds(end - self.clock.t())):
                return
            moves = 10.0 if self.options.has("low-rate", "loadgen") else 20.0
            rows = [
                {
                    "t": start + (bucket + 1) * command["bucketMs"], "type": "rate", "step": step, "bucket": bucket,
                    "player": name, "moves": int(moves * 5), "seconds": 5.0, "packetsIn": 1, "bytesIn": 1,
                    "bytesOut": 1,
                }
                for bucket in range(command["buckets"])
                for name in self.bots
            ]
            append(self.run_dir / "loadgen.ndjson", rows)
            self.reply(seq, "measured", step=step, lines={"rate": len(rows)}, minMovesPerSec=moves)

        threading.Thread(target=work, daemon=True).start()

    def on_leave(self, command, cancel):
        count = len(self.bots)
        while self.bots:
            name = self.bots.pop()
            self.line(type="leave", player=name, cause="command", detail=None)
        self.reply(command["seq"], "left", count=count)

    def on_quit(self, command, cancel):
        self.reply(command["seq"], "bye")
        if self.options.has("no-exit", "loadgen"):
            time.sleep(60)
        os._exit(self.exit_code)


if __name__ == "__main__":
    Loadgen(Options(sys.argv[1:])).run()
