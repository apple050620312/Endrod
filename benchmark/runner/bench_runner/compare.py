"""一次比較：分配 CPU、排定順序、逐一執行、無效時整對重跑；以及製作黃金世界。"""

from __future__ import annotations

import contextlib
import os
import random
import re
import subprocess
import tempfile
from datetime import datetime, timezone
from pathlib import Path

from . import contract, guard, platforms, workspace
from .config import Arm, Config
from .output import Sanitizer, TextLog, sha256_file, sha256_json, sha256_tree, write_json
from .process import Child
from .runflow import Context, Options, Run, RunSpec, preflight, resolve_scenario

POST_RUN_TIMEOUT = 1800


def allocate(cores: list[list[int]], server=None, loadgen=None) -> dict:
    """以實體核心為單位分配：預設最後兩個核心給 loadgen，其餘給伺服器。"""
    available = {cpu for core in cores for cpu in core}
    if server is None and loadgen is None:
        reserved = 2 if len(cores) >= 4 else 1 if len(cores) >= 2 else 0
        flat = lambda part: sorted(cpu for core in part for cpu in core)
        if not reserved:
            return {"server": flat(cores), "loadgen": flat(cores)}
        return {"server": flat(cores[:-reserved]), "loadgen": flat(cores[-reserved:])}
    if not server or not loadgen:
        raise guard.SetupError("cpus 要同時指定 server 與 loadgen")
    if not set(server) <= available or not set(loadgen) <= available:
        raise guard.SetupError(f"cpus 裡有不能使用的邏輯處理器，可用的是 {sorted(available)}")
    if set(server) & set(loadgen):
        raise guard.SetupError("伺服器與 loadgen 的邏輯處理器不可重疊")
    return {"server": sorted(server), "loadgen": sorted(loadgen)}


def build_context(config: Config, options: Options) -> Context:
    platform = platforms.load()
    cpus = allocate(platform.topology(), config.server_cpus, config.loadgen_cpus)
    return Context(
        config=config,
        options=options,
        platform=platform,
        host=(options.host_info or platform.host_info)(),
        cpus=cpus,
        masks={name: format(sum(1 << c for c in ids), "X") for name, ids in cpus.items()},
        canary_path=config.output_dir / "canary-baseline.json",
    )


@contextlib.contextmanager
def single_server_lock(path: Path | None = None):
    """同時最多一個測試伺服器。程序結束時作業系統會放開鎖。"""
    path = path or Path(tempfile.gettempdir()) / "lightcone-bench-server.lock"
    handle = open(path, "a+b")
    try:
        try:
            if os.name == "nt":
                import msvcrt

                handle.seek(0)
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise guard.SetupError("另一個 runner 正在執行測試伺服器") from error
        yield
    finally:
        handle.close()


def check_setup(context: Context) -> None:
    """啟動任何東西之前可以先確認的事。"""
    config = context.config
    guard.check_consent(config.server_dir, context.options.consent_file)
    for arm in config.arms:
        workspace.check_config_source(arm.config_dir, context.options.consent_file)
        for index in range(len(config.scenario["variants"])):
            params = resolve_scenario(config.scenario, index)["params"]
            guard.check_server_config(arm.config_dir, params["distance"])
        guard.check_tick_threads(arm.config_dir, arm.server_kind, arm.tick_threads)
        guard.check_spark(arm.config_dir)
    workspace.ensure_outside(
        config.server_dir,
        [
            config.output_dir, config.world_dir, config.scenario_plugin, config.metrics_plugin,
            config.loadgen_artifact, *(a.jar for a in config.arms), *(a.config_dir for a in config.arms),
        ],
    )


def world_paths(config: Config, variant: int) -> tuple[Path, Path]:
    stem = f"{config.scenario['id']}-v{config.scenario['version']}-var{variant}"
    return config.world_dir / f"{stem}.zip", config.world_dir / f"{stem}.json"


def params_sha(scenario: dict) -> str:
    return sha256_json({key: scenario[key] for key in ("id", "version", "seed", "params", "steps")})


def load_world(config: Config, variant: int) -> tuple[Path, str, str]:
    """回傳 (壓縮檔, worldSha256, structureSha256)。"""
    archive, record = world_paths(config, variant)
    if not archive.is_file() or not record.is_file():
        raise guard.SetupError(f"缺少黃金世界 {archive.name}，請先執行 build-world")
    saved = contract.load_json(record)
    if saved.get("paramsSha256") != params_sha(resolve_scenario(config.scenario, variant)):
        raise guard.SetupError(f"{archive.name} 是用不同的情境參數做的，請重新執行 build-world")
    digest = sha256_file(archive)
    if digest != saved.get("worldSha256"):
        raise guard.SetupError(f"{archive.name} 的雜湊和製作時的紀錄不同")
    return archive, digest, saved["structureSha256"]


def java_info(java: list[str]) -> dict:
    try:
        result = subprocess.run(
            [*java, "-XshowSettings:properties", "-version"],
            capture_output=True,
            timeout=30,
            env=guard.child_environment(),
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        raise guard.SetupError(f"無法執行 Java（{java[0]}）：{error}") from error
    text = result.stderr.decode("utf-8", "replace") + result.stdout.decode("utf-8", "replace")
    found = {}
    for key, name in (("vendor", "java.vendor"), ("version", "java.version")):
        match = re.search(rf"^\s*{re.escape(name)} = (.+?)\s*$", text, re.MULTILINE)
        if not match:
            raise guard.SetupError(f"無法從 {java[0]} 取得 {name}")
        found[key] = match[1]
    return found


def arm_hashes(config: Config, arm: Arm) -> dict:
    return {
        "jar": sha256_file(arm.jar),
        "config": sha256_tree(arm.config_dir),
        "scenarioPlugin": sha256_file(config.scenario_plugin),
        "metricsPlugin": sha256_file(config.metrics_plugin),
        "loadgen": sha256_file(config.loadgen_artifact),
    }


def pair_orders(config: Config, rng: random.Random) -> list[list[str]]:
    arms = [a.arm for a in config.arms]
    orders = []
    for pair in range(config.pairs):
        if config.ordering == "randomized":
            orders.append(rng.sample(arms, len(arms)))
        else:
            orders.append(arms[::-1] if config.ordering == "abba" and pair % 2 else list(arms))
    return orders


def _entry(sequence: int, arm: str, scenario_id: str, pair: int, order: int, attempt: int, variants: int) -> dict:
    return {
        "runId": f"{sequence:03d}_{arm}_{scenario_id}",
        "arm": arm,
        "pairIndex": pair,
        "orderInPair": order,
        "attempt": attempt,
        "variantIndex": pair % variants,
        "status": "planned",
    }


def plan(config: Config, hashes: dict, now: datetime) -> dict:
    scenario = config.scenario
    rng = random.Random(config.seed)
    step_order = list(range(len(scenario["steps"])))
    if scenario["stepOrder"] == "shuffled":
        rng.shuffle(step_order)
    runs = []
    for pair, order in enumerate(pair_orders(config, rng)):
        for position, arm in enumerate(order):
            runs.append(_entry(len(runs) + 1, arm, scenario["id"], pair, position, 1, len(scenario["variants"])))
    number, name = 1, config.name
    while (config.output_dir / f"{now:%Y-%m-%d}_{name}_{scenario['id']}").exists():
        number += 1
        name = f"{config.name}-{number}"
    return {
        "schemaVersion": contract.SCHEMA_VERSION,
        "comparisonId": f"{now:%Y-%m-%d}_{name}_{scenario['id']}",
        "createdAtUtc": f"{now:%Y-%m-%dT%H:%M:%S}.{now.microsecond // 1000:03d}Z",
        "level": config.level,
        "seed": config.seed,
        "scenario": scenario,
        "stepOrder": step_order,
        "arms": [
            {
                "arm": a.arm,
                "label": a.label,
                "serverKind": a.server_kind,
                "commit": a.commit,
                "jarSha256": hashes[a.arm]["jar"],
                "configSha256": hashes[a.arm]["config"],
            }
            for a in config.arms
        ],
        "pairs": config.pairs,
        "ordering": config.ordering,
        "primaryMetrics": config.primary_metrics,
        "runs": runs,
    }


def schedule_rerun(comparison: dict, entry: dict, max_attempts: int) -> None:
    """一個 run 無效就整對重跑：同一次嘗試裡還沒跑的跳過，緊接著排下一次。"""
    runs = comparison["runs"]
    block = [r for r in runs if (r["pairIndex"], r["attempt"]) == (entry["pairIndex"], entry["attempt"])]
    for other in block:
        if other["status"] == "planned":
            other["status"] = "skipped"
    if entry["attempt"] >= max_attempts:
        return
    position = max(runs.index(r) for r in block) + 1
    scenario = comparison["scenario"]
    new = [
        _entry(
            len(runs) + offset + 1, r["arm"], scenario["id"], r["pairIndex"], r["orderInPair"],
            r["attempt"] + 1, len(scenario["variants"]),
        )
        for offset, r in enumerate(sorted(block, key=lambda r: r["orderInPair"]))
    ]
    runs[position:position] = new


def post_run(context: Context, run_dir: Path, comparison_dir: Path) -> None:
    """run 結束後的 verifier 與報表工具。"""
    places = {
        "{runDir}": str(run_dir),
        "{serverDir}": str(context.config.server_dir),
        "{comparisonDir}": str(comparison_dir),
    }
    for command in context.config.post_run:
        argv = command
        for key, value in places.items():
            argv = [a.replace(key, value) for a in argv]
        log = TextLog(run_dir / "postrun.log", Sanitizer(run_dir))
        child = None
        try:
            tree = context.platform.spawn(argv, str(run_dir), guard.child_environment(), None)
            child = Child(tree, log.write, log.write)
            code = child.proc.wait(timeout=POST_RUN_TIMEOUT)
            if code:
                context.options.log(f"後續指令 {Path(argv[0]).name} 結束代碼 {code}，見 postrun.log")
        except (OSError, subprocess.TimeoutExpired) as error:
            context.options.log(f"後續指令 {Path(argv[0]).name} 失敗：{error}")
        finally:
            if child:
                child.close()
            log.close()


def run_comparison(context: Context) -> tuple[Path, dict]:
    config, options = context.config, context.options
    check_setup(context)
    worlds = {i: load_world(config, i) for i in range(len(config.scenario["variants"]))}
    hashes = {a.arm: arm_hashes(config, a) for a in config.arms}
    jvms = {a.arm: java_info(a.java) for a in config.arms}
    arms = {a.arm: a for a in config.arms}

    with single_server_lock(options.lock_path):
        config.output_dir.mkdir(parents=True, exist_ok=True)
        config.server_dir.mkdir(parents=True, exist_ok=True)
        comparison = plan(config, hashes, datetime.now(timezone.utc))
        if errors := contract.schema_errors("comparison", comparison):
            raise guard.SetupError("比較設定不符合 schema：" + "；".join(errors[:3]))
        root = config.output_dir / comparison["comparisonId"]
        (root / "runs").mkdir(parents=True)

        def save():
            write_json(root / "comparison.json", comparison)

        save()
        while entry := next((r for r in comparison["runs"] if r["status"] == "planned"), None):
            if options.stop_event.is_set():
                break
            arm = arms[entry["arm"]]
            archive, world_sha, structure_sha = worlds[entry["variantIndex"]]
            run_dir = root / "runs" / entry["runId"]
            spec = RunSpec(
                arm=arm,
                scenario=resolve_scenario(config.scenario, entry["variantIndex"]),
                run_id=entry["runId"],
                comparison_id=comparison["comparisonId"],
                pair_index=entry["pairIndex"],
                order_in_pair=entry["orderInPair"],
                attempt=entry["attempt"],
                variant_index=entry["variantIndex"],
                step_order=comparison["stepOrder"],
                world_archive=archive,
                world_sha=world_sha,
                structure_sha=structure_sha,
                hashes=arm_hashes(config, arm),
                jvm=jvms[arm.arm],
                run_dir=run_dir,
            )
            # 比較途中檔案被換掉的話，前後的 run 就不是同一個東西
            if spec.hashes != hashes[arm.arm]:
                raise guard.SetupError(f"arm {arm.arm} 的檔案在比較途中被改過")
            entry["status"] = "running"
            save()
            options.log(f"開始 {entry['runId']}（第 {entry['pairIndex']} 對，第 {entry['attempt']} 次）")
            run = Run(context, spec)
            entry["status"] = run.execute()
            options.log(f"{entry['runId']}：{entry['status']} {'、'.join(run.reasons)}")
            if entry["status"] == "invalid" and not options.stop_event.is_set():
                if run.blocked:
                    save()
                    options.log("不符合開跑條件，停止整個比較，不硬跑")
                    break
                schedule_rerun(comparison, entry, config.max_attempts)
            save()
            if not run.blocked:
                post_run(context, run_dir, root)
        return root, comparison


def pairs_completed(comparison: dict) -> int:
    """有幾對在某一次嘗試裡每個 arm 都是 valid。"""
    blocks: dict = {}
    for run in comparison["runs"]:
        blocks.setdefault((run["pairIndex"], run["attempt"]), []).append(run["status"])
    return len({pair for (pair, _), statuses in blocks.items() if all(s == "valid" for s in statuses)})


def build_worlds(context: Context, arm_name: str | None = None) -> bool:
    config, options = context.config, context.options
    check_setup(context)
    arm = next((a for a in config.arms if a.arm == (arm_name or config.arms[0].arm)), None)
    if arm is None:
        raise guard.SetupError(f"沒有代號 {arm_name} 的 arm")
    hashes, jvm = arm_hashes(config, arm), java_info(arm.java)
    with single_server_lock(options.lock_path):
        config.server_dir.mkdir(parents=True, exist_ok=True)
        config.world_dir.mkdir(parents=True, exist_ok=True)
        for variant in range(len(config.scenario["variants"])):
            if "availableMemoryMinMb" in preflight(context):
                raise guard.SetupError("可用記憶體不足，不啟動伺服器")
            scenario = resolve_scenario(config.scenario, variant)
            archive, record = world_paths(config, variant)
            stamp = f"{datetime.now(timezone.utc):%Y%m%dT%H%M%S%f}"
            spec = RunSpec(
                arm=arm, scenario=scenario, run_id=f"000_{arm.arm}_build", comparison_id="",
                pair_index=0, order_in_pair=0, attempt=1, variant_index=variant,
                step_order=list(range(len(scenario["steps"]))), world_archive=None, world_sha="",
                structure_sha="", hashes=hashes, jvm=jvm,
                run_dir=config.output_dir / "world-builds" / f"{archive.stem}-{stamp}",
            )
            options.log(f"製作 {archive.name}")
            run = Run(context, spec)
            structure = run.build_world()
            if structure is None:
                options.log(f"製作失敗：{'、'.join(run.session.reasons)}（見 {spec.run_dir}）")
                return False
            workspace.pack_world(config.server_dir, archive)
            write_json(record, {
                "scenarioId": scenario["id"],
                "scenarioVersion": scenario["version"],
                "paramsSha256": params_sha(scenario),
                "structureSha256": structure,
                "worldSha256": sha256_file(archive),
                "serverKind": arm.server_kind,
            })
    return True
