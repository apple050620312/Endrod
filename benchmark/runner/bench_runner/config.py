"""測試設定檔（JSON）。範例見 config.example.json。

相對路徑以設定檔所在資料夾為準。argv 裡可以用 {configDir}；
jvmArgs 與 postRun 另外可以用 {runDir}、{serverDir}。
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from pathlib import Path

from . import contract
from .guard import SetupError, check_jvm_args

LEVELS = ("aa", "smoke", "quick", "full", "sweep")
ORDERINGS = ("abba", "randomized", "single")
PREFLIGHT = {"minAvailableMb": 8192, "minCommitMb": 8192, "maxCpuMedianPct": 10, "cpuSampleSeconds": 5}
CANARY = {"mbSingle": 800, "threads": 6, "mbPerThread": 600}


@dataclass
class Arm:
    arm: str
    label: str
    server_kind: str
    commit: str
    dirty: bool
    mc_version: str
    jar: Path
    config_dir: Path
    java: list[str]
    jvm_args: list[str]
    gc: str
    heap_mb: int
    tick_threads: int | None
    scheduler: str | None
    grid_exponent: int | None


@dataclass
class Config:
    name: str
    level: str
    seed: int
    scenario: dict
    pairs: int
    ordering: str
    primary_metrics: list[str]
    output_dir: Path
    server_dir: Path
    world_dir: Path
    scenario_plugin: Path
    metrics_plugin: Path
    loadgen_command: list[str]
    loadgen_artifact: Path
    loadgen_protocol: int
    join_interval_ms: int
    arms: list[Arm]
    server_cpus: list[int] | None = None
    loadgen_cpus: list[int] | None = None
    preflight: dict = field(default_factory=lambda: dict(PREFLIGHT))
    canary: dict = field(default_factory=lambda: dict(CANARY))
    max_attempts: int = 3
    post_run: list[list[str]] = field(default_factory=list)


def default_jvm_args(gc: str, heap_mb: int) -> list[str]:
    if gc == "ZGC":
        collector = ["-XX:+UseZGC", "-XX:ConcGCThreads=2"]
    else:
        collector = ["-XX:+UseG1GC", "-XX:MaxGCPauseMillis=100", "-XX:ParallelGCThreads=4", "-XX:ConcGCThreads=1"]
    return [
        f"-Xms{heap_mb}M",
        f"-Xmx{heap_mb}M",
        *collector,
        "-XX:+AlwaysPreTouch",
        "-XX:+DisableExplicitGC",
        '-Xlog:gc*,safepoint:file="{runDir}/gc.log":time,uptime,level,tags',
        "-XX:StartFlightRecording=filename={runDir}/recording.jfr,settings=default,maxsize=256m",
    ]


def load(path: Path) -> Config:
    path = Path(path).resolve()
    try:
        raw = contract.load_json(path)
    except (OSError, ValueError) as error:
        raise SetupError(f"讀不到設定檔 {path.name}：{error}") from error
    try:
        return _build(raw, path.parent)
    except KeyError as error:
        raise SetupError(f"設定檔缺少欄位 {error.args[0]}") from error
    except (OSError, ValueError, TypeError, AttributeError) as error:
        raise SetupError(f"設定檔格式錯誤或引用的檔案讀不到：{error}") from error


def _build(raw: dict, base: Path) -> Config:
    def resolve(value: str) -> Path:
        return (base / value).resolve()

    def argv(value) -> list[str]:
        items = [value] if isinstance(value, str) else list(value)
        if not items or not all(isinstance(v, str) for v in items):
            raise SetupError("指令必須是字串或字串陣列")
        return [v.replace("{configDir}", str(base)) for v in items]

    scenario = contract.load_json(resolve(raw["scenario"]))
    errors = contract.schema_errors("scenario", scenario)
    if errors:
        raise SetupError("情境檔不符合 schema：" + "；".join(errors[:3]))
    for variant in scenario["variants"]:
        unknown = set(variant) - set(scenario["params"])
        if unknown:
            raise SetupError(f"variants 有 params 沒有的欄位：{sorted(unknown)}")

    arms = []
    for item in raw["arms"]:
        gc = item.get("gc", "G1")
        heap = item.get("heapMaxMb", 4096)
        args = item.get("jvmArgs")
        args = default_jvm_args(gc, heap) if args is None else list(args)
        check_jvm_args(args)
        jar = resolve(item["jar"])
        paper = item["serverKind"] == "paper"
        arms.append(
            Arm(
                arm=item["arm"],
                label=item["label"],
                server_kind=item["serverKind"],
                commit=item["commit"],
                dirty=bool(item.get("dirty", False)),
                mc_version=item.get("mcVersion") or raw["mcVersion"],
                jar=jar,
                config_dir=resolve(item["configDir"]),
                java=argv(item.get("java", "java")),
                jvm_args=args,
                gc=gc,
                heap_mb=heap,
                tick_threads=None if paper else item["tickThreads"],
                scheduler=None if paper else item.get("scheduler", "default"),
                grid_exponent=None if paper else item.get("gridExponent", 4),
            )
        )

    name, level = raw["name"], raw["level"]
    ordering = raw.get("ordering", "single" if len(arms) == 1 else "abba")
    pairs = raw.get("pairs", 1)
    if not re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", name):
        raise SetupError("name 只能用小寫英文、數字與連字號")
    if level not in LEVELS or ordering not in ORDERINGS:
        raise SetupError(f"level 要是 {LEVELS}，ordering 要是 {ORDERINGS}")
    if len({a.arm for a in arms}) != len(arms) or not arms:
        raise SetupError("arms 不可以是空的，代號不可重複")
    if ordering == "abba" and len(arms) != 2:
        raise SetupError("abba 需要剛好兩個 arm")
    if ordering == "single" and len(arms) != 1:
        raise SetupError("single 只能有一個 arm")
    if level in ("aa", "quick", "full") and len(arms) < 2:
        raise SetupError(f"{level} 至少要兩個 arm")
    if pairs % len(scenario["variants"]):
        raise SetupError(f"pairs 必須是 variants 數量（{len(scenario['variants'])}）的倍數")
    if level == "full" and scenario["params"].get("machineCalibrated") is False:
        raise SetupError("machineCalibrated 為 false 時不可執行 full")
    if level == "aa" and len({(a.jar, a.config_dir) for a in arms}) != 1:
        raise SetupError("aa 的每個 arm 必須是同一個 jar 與設定")

    loadgen = raw["loadgen"]
    cpus = raw.get("cpus") or {}
    config = Config(
        name=name,
        level=level,
        seed=raw.get("seed", 1),
        scenario=scenario,
        pairs=pairs,
        ordering=ordering,
        primary_metrics=raw.get("primaryMetrics", ["perceivedTps"]),
        output_dir=resolve(raw.get("outputDir", "bench-results")),
        server_dir=resolve(raw["serverDir"]),
        world_dir=resolve(raw["worldDir"]),
        scenario_plugin=resolve(raw["scenarioPlugin"]),
        metrics_plugin=resolve(raw["metricsPlugin"]),
        loadgen_command=argv(loadgen["command"]),
        loadgen_artifact=resolve(loadgen["artifact"]),
        loadgen_protocol=loadgen.get("protocol", 777),
        join_interval_ms=loadgen.get("joinIntervalMs", 100),
        arms=arms,
        server_cpus=cpus.get("server"),
        loadgen_cpus=cpus.get("loadgen"),
        preflight={**PREFLIGHT, **raw.get("preflight", {})},
        canary={**CANARY, **raw.get("canary", {})},
        max_attempts=raw.get("maxAttempts", 3),
        post_run=[argv(c) for c in raw.get("postRun", [])],
    )
    for file in [config.scenario_plugin, config.metrics_plugin, config.loadgen_artifact, *(a.jar for a in arms)]:
        if not file.is_file():
            raise SetupError(f"找不到檔案：{file}")
    return config
