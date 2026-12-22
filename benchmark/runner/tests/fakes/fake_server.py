"""假伺服器：同時扮演 bench-scenario 與 bench-metrics 兩個外掛。"""

import json
import os
import subprocess
import sys
import threading
import time
from pathlib import Path

from common import Clock, Options, append, compact, emit

STRUCTURE = "5" * 64


class Server:
    def __init__(self, options):
        self.options = options
        properties = dict(
            arg[2:].split("=", 1) for arg in options.rest if arg.startswith("-Dbench.") and "=" in arg
        )
        self.run_dir = Path(properties["bench.runDir"])
        self.clock = Clock(int(properties["bench.t0UnixMs"]), options.speed)
        self.scenario = json.loads((self.run_dir / "scenario.json").read_text(encoding="utf-8"))
        self.params = self.scenario["params"]
        self.outstanding = {"scenario": {}, "metrics": {}}  # seq → 取消用的 Event
        self.frozen = False
        self.step = 0

    # ---------------------------------------------------------------- 輸出

    def log(self, level, text):
        emit(f"[10:00:00 {level}]: {text}")

    def bench(self, source, event, **fields):
        document = {"src": source, "event": event, "t": self.clock.t(), **fields}
        self.log("INFO", f"[bench-{source}] BENCH {compact(document)}")

    def trace(self, prefix):
        self.log("ERROR", f"{prefix}Something failed in {Path.home() / 'server'}")
        emit("java.lang.IllegalStateException: boom")
        emit("\tat net.example.Thing.run(Thing.java:1) ~[server.jar:?]")

    def error(self, source, seq, code, recoverable=False):
        self.bench(source, "error", seq=seq, code=code, message="injected", recoverable=recoverable)

    # ---------------------------------------------------------------- 主迴圈

    def run(self):
        options = self.options
        options.record_pid("server")
        if options.has("spawn-child"):
            child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
            options.record_pid("grandchild", child.pid)
        if options.has("exit-at-start"):
            self.log("ERROR", "Failed to start")
            raise SystemExit(1)
        self.log("INFO", 'Done (1.0s)! For help, type "help"')
        if options.has("exception"):
            self.trace("")
        if options.has("plugin-exception"):
            self.trace("[bench-metrics] ")
        if options.has("garbage-ready"):
            emit("[10:00:00 INFO]: [bench-scenario] BENCH {not json}")
        elif not options.has("no-ready"):
            version = 99 if options.has("bad-ready") else self.scenario["version"]
            kind = os.environ.get("FAKE_KIND") or self.kind()
            self.bench(
                "scenario", "ready", pluginVersion="0.1.0", scenarioId=self.scenario["id"],
                scenarioVersion=version, serverKind=kind,
            )
            self.bench("metrics", "ready", pluginVersion="0.1.0", regionSource=kind, worlds=["minecraft:overworld"])
        for line in sys.stdin:
            self.handle(line.strip())
        # stdin 關了但沒收到 stop：模擬不會自己結束的伺服器
        time.sleep(60)

    def kind(self):
        for arg in self.options.rest:
            if arg.startswith("--kind="):
                return arg.partition("=")[2]
        return "folia"

    def handle(self, line):
        if self.frozen:
            return
        if line == "stop":
            if self.options.has("no-stop"):
                return
            self.log("INFO", "Stopping server")
            os._exit(0)
        name, _, payload = line.partition(" ")
        if name not in ("bench-scenario", "bench-metrics"):
            return
        source = name.removeprefix("bench-")
        command = json.loads(payload)
        if " " in payload:
            raise SystemExit("指令裡有空白字元")
        seq, cmd = command["seq"], command["cmd"]
        target = f"{source}.{cmd}"
        options = self.options
        if options.has("crash", target):
            os._exit(3)
        if options.has("freeze", target):
            self.frozen = True
            return
        if options.has("log-exception", target):
            self.trace("")
        cancel = threading.Event()
        if cmd in ("abort", "close"):
            for old, event in list(self.outstanding[source].items()):
                event.set()
                self.error(source, old, "aborted", recoverable=True)
            self.outstanding[source].clear()
        self.outstanding[source][seq] = cancel
        if options.has("hang", target):
            return
        if options.has("error", target):
            return self.finish_error(source, seq, "internal")
        if options.has("start-in-past", target):
            return self.finish_error(source, seq, "start_in_past", True)
        if options.has("fatal", target):
            return self.bench(source, "fatal", code="internal", message="injected")
        if options.has("garbage", target):
            return emit("[10:00:00 INFO]: [x] BENCH {\"src\":oops}")
        if options.has("bad-schema", target):
            return self.bench(source, "ready", unexpected=True)
        if options.has("wrong-seq", target):
            return self.bench(source, "finished" if source == "scenario" else "closed", seq=seq + 100)
        getattr(self, f"{source}_{cmd}")(command, cancel)

    def reply(self, source, seq, event, **fields):
        self.outstanding[source].pop(seq, None)
        self.bench(source, event, seq=seq, **fields)

    def finish_error(self, source, seq, code, recoverable=False):
        self.outstanding[source].pop(seq, None)
        self.error(source, seq, code, recoverable)

    def later(self, function):
        threading.Thread(target=function, daemon=True).start()

    # ---------------------------------------------------------------- scenario

    def players(self):
        return sum(g["players"] for g in self.params["groups"])

    def scenario_build(self, command, cancel):
        for world in ("world", "world_nether"):
            Path(world).mkdir(exist_ok=True)
            Path(world, "level.dat").write_bytes(world.encode())
        Path("world", "session.lock").write_bytes(b"x")
        self.bench("scenario", "progress", seq=command["seq"], done=1, total=1)
        self.reply("scenario", command["seq"], "built", structureSha256=STRUCTURE)

    def scenario_prepare(self, command, cancel):
        if not Path("world", "level.dat").is_file():
            return self.finish_error("scenario", command["seq"], "io_error")
        self.bench("scenario", "progress", seq=command["seq"], done=1, total=1)
        self.reply("scenario", command["seq"], "prepared", structureSha256=command["structureSha256"])

    def scenario_step(self, command, cancel):
        self.step = command["step"]
        self.reply("scenario", command["seq"], "step_ready", step=self.step, entities=10, players=self.players())

    def checks(self, passed):
        return [
            {"name": "player_count", "expected": self.players(), "actual": self.players(), "pass": True},
            {"name": "entity_count", "expected": 10, "actual": 10 if passed else 3, "pass": passed},
        ]

    def scenario_check(self, command, cancel):
        passed = not self.options.has("check-fail")
        self.reply("scenario", command["seq"], "checked", step=command["step"], checks=self.checks(passed), **{"pass": passed})

    def scenario_measure(self, command, cancel):
        seq, step = command["seq"], command["step"]
        if self.options.has("no-ack", "scenario.measure"):
            return
        self.bench("scenario", "measuring", seq=seq, step=step)
        if self.options.has("crash-during", "scenario.measure"):
            os._exit(3)
        if self.options.has("hang-after-ack", "scenario.measure"):
            return

        def work():
            end = command["measureStartT"] + command["buckets"] * command["bucketMs"]
            if cancel.wait(self.clock.seconds(end - self.clock.t())):
                return
            rows = []
            if "rigs" in self.params:
                sites = [g["name"] for g in self.params["groups"]]
                for site in sites:
                    for kind, key in (("clock", "clocksPerSite"), ("hopper", "hoppersPerSite")):
                        for index in range(self.params["rigs"][key]):
                            rows.append({
                                "t": self.clock.t(), "step": step, "rigId": f"{kind}-{site}-{index:02d}",
                                "kind": kind, "site": site, "ticks": 100, "count": 5, "periodTicks": 20,
                            })
                append(self.run_dir / "rigs.ndjson", rows)
            passed = not self.options.has("postcheck-fail")
            self.reply(
                "scenario", seq, "measured", step=step, checks=self.checks(passed),
                lines={"rigs": len(rows)}, **{"pass": passed},
            )

        self.later(work)

    def scenario_finish(self, command, cancel):
        self.reply("scenario", command["seq"], "finished")

    def scenario_abort(self, command, cancel):
        self.reply("scenario", command["seq"], "aborted")

    # ---------------------------------------------------------------- metrics

    def stop_watching(self):
        if watch := getattr(self, "watch", None):
            watch.set()

    def metrics_watch(self, command, cancel):
        self.stop_watching()
        self.watch = stop = threading.Event()
        step, period = command["step"], command["windowSeconds"] * 1000
        self.reply("metrics", command["seq"], "watching", step=step)

        def work():
            window = 0
            while not stop.wait(self.clock.seconds(period)):
                unstable = self.options.has("unstable") or (self.options.has("unstable-later") and step > 0)
                self.bench(
                    "metrics", "sample", step=step, window=window, regionCount=2, chunks=1000,
                    msptMedianMax=10.0 + (window % 2) * 10 if unstable else 10.0,
                )
                window += 1

        if not self.options.has("no-samples"):
            self.later(work)

    def metrics_measure(self, command, cancel):
        self.stop_watching()
        seq, step = command["seq"], command["step"]
        self.bench("metrics", "measuring", seq=seq, step=step)

        def work():
            start = command["measureStartT"]
            end = start + command["buckets"] * command["bucketMs"]
            if cancel.wait(self.clock.seconds(end - self.clock.t())):
                return
            players, regions = [], []
            for bucket in range(command["buckets"]):
                t = start + (bucket + 1) * command["bucketMs"]
                number = 0
                for index, group in enumerate(self.params["groups"]):
                    region = f"w0:{index + 1}"
                    regions.append({
                        "t": t, "step": step, "bucket": bucket, "regionId": region, "ticks": 100, "seconds": 5.0,
                        "players": group["players"], "entities": 10, "chunks": 500, "msptP50": 1.0,
                        "msptP95": 1.0, "msptMax": 1.0, "msptSamples": [1.0], "util": 0.0002,
                        "isNew": False, "isGone": False,
                    })
                    for _ in range(group["players"]):
                        players.append({
                            "t": t, "step": step, "bucket": bucket, "player": f"b{number:04d}", "ticks": 100,
                            "seconds": 5.0, "regionId": region, "regionChanges": 0, "x": 4, "z": 4,
                        })
                        number += 1
            append(self.run_dir / "players.ndjson", players)
            append(self.run_dir / "regions.ndjson", regions)
            self.reply("metrics", seq, "measured", step=step, lines={"players": len(players), "regions": len(regions)})

        self.later(work)

    def metrics_close(self, command, cancel):
        self.stop_watching()
        self.reply("metrics", command["seq"], "closed")


def main():
    argv = sys.argv[1:]
    if "-version" in argv:
        sys.stderr.write("Property settings:\n    java.vendor = Fake Vendor\n    java.version = 25.0.1\n")
        return
    Server(Options(argv)).run()


if __name__ == "__main__":
    main()
