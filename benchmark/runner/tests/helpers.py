"""測試用的沙箱：假伺服器資料夾、設定檔、黃金世界與快轉的時鐘。

整套測試不建立任何 EULA 檔案：同意紀錄的檔名在 Options 裡換成假的。
"""

import copy
import json
import socket
import sys
import tempfile
import zipfile
from pathlib import Path

sys.dont_write_bytecode = True

TESTS = Path(__file__).resolve().parent
RUNNER = TESTS.parent
CONTRACT = RUNNER.parent / "contract"
for entry in (str(RUNNER), str(CONTRACT)):
    if entry not in sys.path:
        sys.path.insert(0, entry)

import contract_checks  # noqa: E402
from bench_runner import compare, config, contract  # noqa: E402
from bench_runner.output import sha256_file, write_json  # noqa: E402
from bench_runner.runflow import Options, resolve_scenario  # noqa: E402

CONSENT = "fake-consent.txt"
PYTHON = getattr(sys, "_base_executable", None) or sys.executable
SPEED = 100.0

HOST = {
    "cpu": "Test CPU", "physicalCores": 8, "logicalCores": 16, "ramMb": 32768, "osName": "Test OS",
    "osBuild": "1", "powerPlan": "balanced", "defenderExcluded": None,
}


class FakeProbe:
    values = {
        "cpuTotalPct": 1.0, "availableMb": 16000.0, "commitAvailableMb": 20000.0,
        "pagesInputPerSec": 0.0, "cpuPerfPct": 100.0,
    }

    def __init__(self, **overrides):
        self.current = {**self.values, **overrides}

    def sample(self):
        return dict(self.current)

    def close(self):
        pass


def seconds(real: float) -> float:
    """把實際秒數換成快轉時鐘的秒數。"""
    return real * SPEED


def timeouts(**overrides) -> dict:
    keys = [
        "serverReady", "loadgenReady", "serverStop", "loadgenExit",
        "scenario.build", "scenario.prepare", "scenario.step", "scenario.check", "scenario.measure",
        "scenario.measure.ack", "scenario.finish", "scenario.abort",
        "metrics.watch", "metrics.measure", "metrics.measure.ack", "metrics.close",
        "loadgen.join", "loadgen.path", "loadgen.measure", "loadgen.measure.ack", "loadgen.leave", "loadgen.quit",
    ]
    values = {key: seconds(15) for key in keys}
    values.update({k.replace("__", "."): seconds(v) for k, v in overrides.items()})
    return values


def tiny_scenario(sid: str = "S2", steps: int = 1) -> dict:
    scenario = contract.load_json(CONTRACT / "scenarios" / f"{sid}.default.json")
    scenario = copy.deepcopy(scenario)
    scenario["variants"] = [{}]
    scenario["steps"] = scenario["steps"][:steps]
    # maxSeconds 放寬，忙碌的機器上才不會誤判成暖機不穩定
    stability = {"minSeconds": 15, "maxSeconds": 200, "windowSeconds": 5}
    scenario["timing"] = {
        "warmup": dict(stability), "settle": dict(stability), "measureSeconds": 5, "bucketSeconds": 5,
    }
    for group in scenario["params"]["groups"]:
        group["players"] = 2
    if "rigs" in scenario["params"]:
        scenario["params"]["rigs"].update(clocksPerSite=1, hoppersPerSite=1)
    return scenario


def free_port() -> int:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


class Sandbox:
    def __init__(self, scenario: dict | None = None):
        self._temp = tempfile.TemporaryDirectory(prefix="bench-runner-test-", ignore_cleanup_errors=True)
        self.root = Path(self._temp.name).resolve()
        for name in ("server", "config", "config/config", "bin", "worlds", "out", "pids"):
            (self.root / name).mkdir()
        self.server = self.root / "server"
        self.pids = self.root / "pids"
        self.scenario = scenario or tiny_scenario()
        self.port = free_port()
        self.consent("eula=true\n")
        self.properties()
        self.paper_global()
        for name in ("server.bin", "scenario.bin", "metrics.bin", "loadgen.bin"):
            (self.root / "bin" / name).write_bytes(name.encode())
        self.messages: list[str] = []

    def cleanup(self):
        self._temp.cleanup()

    def consent(self, text: str | None):
        path = self.server / CONSENT
        if text is None:
            path.unlink(missing_ok=True)
        else:
            path.write_text(text, encoding="utf-8")

    def properties(self, **overrides):
        distance = self.scenario["params"]["distance"]
        values = {
            "server-ip": "127.0.0.1", "server-port": self.port, "online-mode": "false",
            "network-compression-threshold": -1, "level-name": "world",
            "level-type": "minecraft:flat", "generate-structures": "false",
            "view-distance": distance["viewDistance"], "simulation-distance": distance["simulationDistance"],
            "sync-chunk-writes": "false",
        }
        values.update({k.replace("_", "-"): v for k, v in overrides.items()})
        (self.root / "config/server.properties").write_text(
            "".join(f"{k}={v}\n" for k, v in values.items()), encoding="utf-8"
        )

    def paper_global(self, threads="4", spark="spark:\n  enabled: false\n"):
        (self.root / "config/config/paper-global.yml").write_text(
            f"threaded-regions:\n  threads: {threads}\n{spark}", encoding="utf-8"
        )

    def make_worlds(self):
        scenario = self.scenario
        for variant in range(len(scenario["variants"])):
            stem = f"{scenario['id']}-v{scenario['version']}-var{variant}"
            archive = self.root / "worlds" / f"{stem}.zip"
            with zipfile.ZipFile(archive, "w") as bundle:
                bundle.writestr("world/level.dat", b"level")
            write_json(self.root / "worlds" / f"{stem}.json", {
                "paramsSha256": compare.params_sha(resolve_scenario(scenario, variant)),
                "structureSha256": "5" * 64,
                "worldSha256": sha256_file(archive),
            })

    def java(self, faults) -> list[str]:
        return [
            PYTHON, "-S", str(TESTS / "fakes" / "fake_server.py"), f"--speed={SPEED}", f"--pid-dir={self.pids}",
            *(f"--fault={f}" for f in faults),
        ]

    def write_config(self, arms=1, server_faults=(), loadgen_faults=(), **extra) -> Path:
        write_json(self.root / "scenario.json", self.scenario)
        arm_list = [
            {
                "arm": chr(ord("A") + i), "label": f"arm-{i}", "serverKind": "folia", "commit": "1" * 40,
                "jar": "bin/server.bin", "configDir": "config", "java": self.java(server_faults),
                "tickThreads": 4,
            }
            for i in range(arms)
        ]
        document = {
            "name": "test", "level": "smoke", "seed": 3, "scenario": "scenario.json",
            "pairs": 1, "outputDir": "out", "serverDir": "server", "worldDir": "worlds",
            "scenarioPlugin": "bin/scenario.bin", "metricsPlugin": "bin/metrics.bin",
            "loadgen": {
                "command": [
                    PYTHON, "-S", str(TESTS / "fakes" / "fake_loadgen.py"), f"--speed={SPEED}",
                    f"--pid-dir={self.pids}", *(f"--fault={f}" for f in loadgen_faults),
                ],
                "artifact": "bin/loadgen.bin", "joinIntervalMs": 10,
            },
            "mcVersion": "26.3", "arms": arm_list, "maxAttempts": 1,
            "preflight": {"cpuSampleSeconds": 0},
            "canary": {"mbSingle": 1, "threads": 1, "mbPerThread": 1},
            **extra,
        }
        write_json(self.root / "harness.json", document)
        return self.root / "harness.json"

    def options(self, probe=None, canary=None, **timeout_overrides) -> Options:
        return Options(
            log=self.messages.append,
            clock_speed=SPEED,
            timeouts=timeouts(**timeout_overrides),
            consent_file=CONSENT,
            probe_factory=lambda: probe or FakeProbe(),
            canary_run=canary or (lambda spec: {"single": 1.0, "multi": 1.0}),
            host_info=lambda: dict(HOST),
            lock_path=self.root / "lock",
        )

    def context(self, path: Path, options: Options | None = None):
        return compare.build_context(config.load(path), options or self.options())

    def run(self, server_faults=(), loadgen_faults=(), probe=None, canary=None, config_extra=None,
            arms=1, **timeout_overrides):
        """跑一次比較，回傳 (比較目錄, comparison, 第一個 run 的目錄, run.json)。"""
        self.make_worlds()
        path = self.write_config(arms, server_faults, loadgen_faults, **(config_extra or {}))
        context = self.context(path, self.options(probe, canary, **timeout_overrides))
        root, comparison = compare.run_comparison(context)
        run_dir = root / "runs" / comparison["runs"][0]["runId"]
        return root, comparison, run_dir, read_json(run_dir / "run.json")


def read_json(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def read_ndjson(path: Path) -> list:
    return [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines()]


def validation_errors(run_dir: Path, allow_unfinished: bool = False) -> list[str]:
    """契約的 --run-dir 檢查。

    元件掛掉或從沒啟動時，對話紀錄一定收不了尾；allow_unfinished 只略過這一類訊息。
    """
    errors = contract_checks.run_dir_errors(run_dir)
    if allow_unfinished:
        errors = [e for e in errors if not (e.startswith("control.ndjson ") and "結束時" in e)]
    return errors
