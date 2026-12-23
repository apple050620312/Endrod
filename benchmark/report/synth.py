"""產生合成的比較目錄，用來測試與展示報表工具。

這裡的每一個數字都是用亂數和簡化模型算出來的，不是量測結果，也不代表任何伺服器的效能。
產生的 run.json 會在 hardware.cpu 標上 SYNTHETIC，報表看到就會加上警告。

用法：python synth.py <輸出目錄> [--scenario S2] [--effect 0.3] [--pairs 8] [--seed 1]
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
from datetime import datetime, timezone
from pathlib import Path

from load import resolve_params, write_json, write_text

SCENARIO_DIR = Path(__file__).resolve().parent.parent / "contract" / "scenarios"
MARK = "SYNTHETIC（合成資料，不是量測結果）"
T0 = 1_800_000_000_000
STEP_SPACING_MS = 100_000


def _hex(text: str, length: int = 64) -> str:
    return hashlib.sha256(text.encode()).hexdigest()[:length]


def scenario_template(scenario_id: str, steps: list | None = None, measure_seconds: int = 30, variants: int = 1) -> dict:
    scenario = json.loads((SCENARIO_DIR / f"{scenario_id}.default.json").read_text(encoding="utf-8"))
    if steps is not None:
        scenario["steps"] = steps
    scenario["timing"]["measureSeconds"] = measure_seconds
    scenario["variants"] = scenario["variants"][:variants]
    if "machineCalibrated" in scenario["params"]:
        # 只是讓合成的 full 比較符合契約，不代表真的校正過
        scenario["params"]["machineCalibrated"] = True
    return scenario


def generate(out_dir: Path, scenario_id: str = "S2", *, pairs: int = 8, seed: int = 1, level: str = "full",
             effect: float = 0.0, noise: float = 0.02, steps: list | None = None, measure_seconds: int = 30,
             variants: int = 1, arms: int = 2, fail: dict | None = None, invalid: dict | None = None,
             broken: tuple = (), server_kinds: tuple = ("folia", "lightcone", "canvas")) -> Path:
    """effect：B 版比 A 版好多少（0.3 代表容量多 30%，或切區距離少 30%）。

    fail、invalid：{(arm, pair): 原因代碼}。invalid 的整對會以 attempt 2 重跑。
    broken：正確性檢查要判失敗的 arm。
    """
    out_dir = Path(out_dir)
    fail, invalid = fail or {}, invalid or {}
    generator = random.Random(seed)
    scenario = scenario_template(scenario_id, steps, measure_seconds, variants)
    order = list(range(len(scenario["steps"])))
    if scenario["stepOrder"] == "shuffled":
        generator.shuffle(order)
    names = [chr(ord("A") + i) for i in range(arms)]
    arm_docs = [
        {"arm": arm, "label": f"synthetic-{'base' if arm == 'A' else 'new'}" + ("" if i < 2 else f"-{i}"),
         "serverKind": server_kinds[i % len(server_kinds)], "commit": _hex(f"commit-{arm}", 40),
         "jarSha256": _hex("jar-A" if level == "aa" else f"jar-{arm}"), "configSha256": _hex("config")}
        for i, arm in enumerate(names)
    ]
    runs = []
    for pair in range(pairs):
        pair_factor = 1 + generator.gauss(0, noise * 2)  # 同一對共有的環境漂移
        attempts = 2 if any((arm, pair) in invalid for arm in names) else 1
        for attempt in range(1, attempts + 1):
            for position, arm in enumerate(names if pair % 2 == 0 else names[::-1]):
                run_id = f"{len(runs) + 1:03d}_{arm}_{scenario_id}"
                status, reason = "valid", None
                if (arm, pair) in fail:
                    status, reason = "failed", fail[(arm, pair)]
                elif attempt == 1 and (arm, pair) in invalid:
                    status, reason = "invalid", invalid[(arm, pair)]
                factor = pair_factor * (1 + generator.gauss(0, noise))
                variant = pair % len(scenario["variants"])
                runs.append({"runId": run_id, "arm": arm, "pairIndex": pair, "orderInPair": position,
                             "attempt": attempt, "variantIndex": variant, "status": status})
                _write_run(out_dir / "runs" / run_id, out_dir.name, scenario, order, runs[-1],
                           arm_docs[names.index(arm)], factor, 0.0 if arm == "A" else effect,
                           reason, arm in broken, generator, noise)
    primary = {
        "S1b": ["derived.separation.approach.minSeparatedChunks", "derived.separation.retreat.minSeparatedChunks"],
        "S2": ["perceivedTps", "laggedPlayerRatio", "worstRegionTps.withPlayers.rank.1"],
        "S3": ["derived.fullSpeedDistanceChunks"],
        "S8": ["correctness.status"],
    }[scenario_id]
    write_json(out_dir / "comparison.json", {
        "schemaVersion": 1,
        "comparisonId": f"2026-01-01_synthetic-{level}_{scenario_id}",
        "createdAtUtc": "2026-01-01T00:00:00.000Z",
        "level": level,
        "seed": seed,
        "scenario": scenario,
        "stepOrder": order,
        "arms": arm_docs,
        "pairs": pairs,
        "ordering": "abba" if arms == 2 else ("single" if arms == 1 else "randomized"),
        "primaryMetrics": primary,
        "runs": runs,
    })
    write_text(out_dir / "SYNTHETIC.txt", MARK + "\n")
    return out_dir


def _ndjson(path: Path, rows: list) -> None:
    write_text(path, "".join(json.dumps(r, separators=(",", ":")) + "\n" for r in rows))


def _write_run(folder, comparison_name, scenario, order, entry, arm, factor, effect, reason, broken,
               generator, noise) -> None:
    sid = scenario["id"]
    params = resolve_params(scenario, entry["variantIndex"])
    measure = scenario["timing"]["measureSeconds"]
    buckets = measure // 5
    status = entry["status"]
    start = datetime.fromtimestamp((T0 + 1000 * int(entry["runId"][:3])) / 1000, timezone.utc)
    t0 = T0 + 1000 * int(entry["runId"][:3])
    groups, first = [], 0
    for group in params["groups"]:
        groups.append({"name": group["name"], "firstBot": first, "count": group["players"]})
        first += group["players"]
    players, regions, rigs, os_rows, run_steps = [], [], [], [], []
    # failed 的 run 只量完一半的 step
    finished = len(order) if status != "failed" else len(order) // 2
    for index, ladder_index in enumerate(order):
        step_params = scenario["steps"][ladder_index]
        begin = 60_000 + index * (STEP_SPACING_MS + measure * 1000)
        if index >= finished:
            run_steps.append({"step": index, "params": step_params,
                              "status": "aborted" if index == finished else "skipped", "settled": None,
                              "settleSeconds": None, "measureStartT": None, "measureEndT": None,
                              "precheck": [], "postcheck": []})
            continue
        run_steps.append({"step": index, "params": step_params, "status": "measured", "settled": True,
                          "settleSeconds": 60.0, "measureStartT": begin, "measureEndT": begin + measure * 1000,
                          "precheck": [], "postcheck": []})
        targets, separated = _model(sid, params, step_params, factor, effect)
        for bucket in range(buckets):
            t = begin + (bucket + 1) * 5000
            ticks = {}
            for number, group in enumerate(groups):
                region = "w0:1" if number == 0 or not separated else f"w0:{number + 1}"
                value = targets.get(group["name"], 20.0)
                if value < 19.99:
                    value = max(0.2, min(20.0, value * (1 + generator.gauss(0, noise / 4))))
                ticks[group["name"]] = count = max(0, round(value * 5))
                for bot in range(group["firstBot"], group["firstBot"] + group["count"]):
                    players.append({"t": t, "step": index, "bucket": bucket, "player": f"b{bot:04d}",
                                    "ticks": count, "seconds": 5.0, "regionId": region, "regionChanges": 0,
                                    "x": bot * 2, "z": 0})
            for number, group in enumerate(groups):
                if number and not separated:
                    continue
                members = groups if not separated else [group]
                count = min(ticks[g["name"]] for g in members)
                tick_ms = 8.0 if count >= 100 else 5000 / max(count, 1)
                samples = [round(tick_ms * (1 + 0.05 * i), 3) for i in range(min(5, count))]
                ordered = sorted(samples)
                regions.append({"t": t, "step": index, "bucket": bucket, "regionId": f"w0:{number + 1}",
                                "ticks": count, "seconds": 5.0, "players": sum(g["count"] for g in members),
                                "entities": step_params.get("entityCount", 200), "chunks": 289,
                                "msptP50": ordered[(len(ordered) + 1) // 2 - 1] if ordered else None,
                                "msptP95": ordered[-1] if ordered else None,
                                "msptMax": ordered[-1] if ordered else None, "msptSamples": samples,
                                "util": min(1.0, sum(samples) / 5000) if samples else None, "isNew": False, "isGone": False})
        for second in range(measure):
            os_rows.append({"t": begin + second * 1000, "cpuTotalPct": 40.0, "serverCpuCores": 4.0,
                            "loadgenCpuCores": 0.5, "harnessCpuCores": 0.1, "availableMb": 9000.0,
                            "commitAvailableMb": 12000.0, "pagesInputPerSec": 0, "cpuPerfPct": 100.0})
        if "rigs" in params:
            rigs += _rig_rows(params, groups, players, index, begin + measure * 1000, broken and index == 0)

    failed_like = status == "failed"
    check = lambda value, limit: {"value": value, "limit": limit, "pass": True}
    write_json(folder / "run.json", {
        "schemaVersion": 1, "runId": entry["runId"], "comparisonId": f"2026-01-01_synthetic_{sid}",
        "arm": entry["arm"], "pairIndex": entry["pairIndex"], "orderInPair": entry["orderInPair"],
        "attempt": entry["attempt"], "startedAtUtc": start.strftime("%Y-%m-%dT%H:%M:%S.") + f"{t0 % 1000:03d}Z",
        "scenario": {"id": sid, "version": scenario["version"], "seed": scenario["seed"],
                     "variantIndex": entry["variantIndex"], "params": params,
                     "worldSha256": _hex(f"world-{entry['variantIndex']}")},
        "server": {"kind": arm["serverKind"], "mcVersion": "26.3", "commit": arm["commit"], "dirty": False,
                   "jarSha256": arm["jarSha256"], "viewDistance": params["distance"]["viewDistance"],
                   "simulationDistance": params["distance"]["simulationDistance"],
                   "tickThreads": None if arm["serverKind"] == "paper" else 4,
                   "scheduler": None if arm["serverKind"] == "paper" else "default",
                   "gridExponent": None if arm["serverKind"] == "paper" else 4,
                   "configSha256": arm["configSha256"], "worlds": ["minecraft:overworld"]},
        "jvm": {"vendor": "SYNTHETIC", "version": "25", "args": ["-Xmx4G"], "gc": "G1", "heapMaxMb": 4096},
        "load": {"kind": "protocol-client", "version": "synthetic", "bots": first, "protocol": 1, "groups": groups},
        "harness": {"runnerVersion": "synthetic", "scenarioPluginSha256": _hex("scenario"),
                    "metricsPluginSha256": _hex("metrics"), "loadgenSha256": _hex("loadgen")},
        "hardware": {"cpu": MARK, "physicalCores": 8, "logicalCores": 16, "ramMb": 32768,
                     "serverAffinityMask": "FFF", "loadgenAffinityMask": "F000"},
        "os": {"name": "synthetic", "build": "0", "powerPlan": None, "defenderExcluded": None},
        "timing": {"t0UnixMs": t0, "warmupSeconds": 240.0, "measureSeconds": measure, "bucketSeconds": 5},
        "steps": run_steps,
        "validity": {
            "status": status, "reasons": [reason] if reason else [],
            "checks": {
                "backgroundCpuMedianPct": check(3.0, 10), "backgroundCpuP95Pct": check(6.0, 25),
                "canaryDriftPct": check(1.0, 5), "availableMemoryMinMb": check(9000, 1536),
                "hardFaultSeconds": check(0, 10), "cpuFrequencyDriftPct": check(1.0, 5),
                "loadgenMinMovesPerSec": check(20.0, 19.5), "clientDisconnects": check(0, 0),
            },
        },
    })
    write_json(folder / "scenario.json", {**scenario, "params": params, "variants": [{}]})
    _ndjson(folder / "players.ndjson", players)
    _ndjson(folder / "regions.ndjson", regions)
    _ndjson(folder / "os.ndjson", os_rows)
    if "rigs" in params:
        _ndjson(folder / "rigs.ndjson", rigs)
        if not failed_like:
            write_json(folder / "correctness.json", _correctness(sid, entry["runId"], rigs, broken))


def _model(sid, params, step, factor, effect):
    """極簡化的假模型：回傳 ({組名: TPS}, 前兩組是否分開)。"""
    if sid == "S2":
        capacity = 6000 * (1 + effect) * factor
        return {"hotspot": min(20.0, 20 * capacity / step["entityCount"])}, True
    if sid in ("S1b", "S3"):
        threshold = 90 * (1 - effect) * factor
        separated = step["separationChunks"] >= threshold
        if sid == "S1b":
            return {}, separated
        machine = 9.0 * factor * (1 + effect)
        return {"machine": machine, "neighbor": 20.0 if separated else machine}, separated
    return {}, True


def _rig_rows(params, groups, players, index, end, broken):
    spec, rows = params["rigs"], []
    for group in groups[:2]:
        bot = f"b{group['firstBot']:04d}"
        ticks = sum(p["ticks"] for p in players if p["step"] == index and p["player"] == bot)
        for kind, number, period in (("clock", spec["clocksPerSite"], spec["clockPeriodTicks"]),
                                     ("hopper", spec["hoppersPerSite"], spec["hopperPeriodTicks"])):
            for n in range(number):
                count = ticks // period
                if broken and kind == "hopper" and n == 0:
                    count += 5
                rows.append({"t": end, "step": index, "rigId": f"{kind}-{group['name']}-{n:02d}", "kind": kind,
                             "site": group["name"], "ticks": ticks, "count": count, "periodTicks": period})
    return rows


def _correctness(sid, run_id, rigs, broken):
    def rig_check(kind):
        mine = [r for r in rigs if r["kind"] == kind]
        bad = [{"step": r["step"], "rigId": r["rigId"], "cause": "count_mismatch"}
               for r in mine if abs(r["count"] * r["periodTicks"] - r["ticks"]) > r["periodTicks"]]
        return {"status": "fail" if bad else "pass", "rigs": len(mine), "failedRigs": bad}

    checks = {"items": None, "entities": None, "clocks": rig_check("clock"), "hoppers": rig_check("hopper"), "churn": None}
    if sid == "S8":
        actual = 1100 if broken else 1024
        checks["items"] = {"status": "fail" if broken else "pass",
                           "byItem": [{"item": "minecraft:iron_ingot", "expected": 1024, "actual": actual}]}
        checks["entities"] = {"status": "pass", "expected": 200, "found": 200, "missing": [], "duplicated": [],
                              "unexpected": []}
        checks["churn"] = {"status": "pass", "merges": 12, "splits": 12, "minMerges": 10, "minSplits": 10}
    statuses = {c["status"] for c in checks.values() if c}
    return {"schemaVersion": 1, "runId": run_id, "scenarioId": sid,
            "status": "fail" if "fail" in statuses else "pass", "checks": checks}


def main() -> int:
    parser = argparse.ArgumentParser(description="產生合成的比較目錄（不是量測結果）")
    parser.add_argument("out_dir", type=Path)
    parser.add_argument("--scenario", choices=["S1b", "S2", "S3", "S8"], default="S2")
    parser.add_argument("--pairs", type=int, default=8)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--effect", type=float, default=0.3)
    parser.add_argument("--level", choices=["aa", "smoke", "quick", "full", "sweep"], default="full")
    args = parser.parse_args()
    generate(args.out_dir, args.scenario, pairs=args.pairs, seed=args.seed, effect=args.effect, level=args.level)
    print(f"已產生合成資料：{args.out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
