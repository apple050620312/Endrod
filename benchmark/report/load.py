"""讀取一次比較的輸出目錄，容忍缺檔與壞行，但把問題記下來。"""

from __future__ import annotations

import json
import math
import os
from pathlib import Path

import metrics

SCHEMA_VERSION = 1


class Incompatible(Exception):
    """輸入之間不可比較，或根本不是可讀的比較目錄。"""


def _reject(token):
    raise ValueError(f"JSON 不允許 {token}")


def _finite(value: str) -> float:
    number = float(value)
    if not math.isfinite(number):
        raise ValueError(f"數值超出範圍：{value}")
    return number


def parse_json(text: str):
    return json.loads(text, parse_constant=_reject, parse_float=_finite)


def read_json(path: Path):
    """讀不到或格式錯誤時回傳 None。"""
    try:
        value = parse_json(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError, RecursionError):
        return None
    return value if isinstance(value, dict) else None


def write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(text, encoding="utf-8", newline="\n")
    os.replace(temporary, path)


def write_json(path: Path, value) -> None:
    write_text(path, json.dumps(value, ensure_ascii=False, indent=2, allow_nan=False) + "\n")


def _count(v):
    return type(v) is int and 0 <= v < 2**53


def _number(v):
    return type(v) in (int, float) and 0 <= v <= 1e15


def _optional(v):
    return v is None or _number(v)


def _text(v):
    return type(v) is str


def _flag(v):
    return type(v) is bool


def _samples(v):
    return v is None or (type(v) is list and all(map(_number, v)))


ROW_FIELDS = {
    "players": {"step": _count, "bucket": _count, "player": _text, "ticks": _count, "seconds": _number, "regionId": _text},
    "regions": {
        "step": _count, "bucket": _count, "regionId": _text, "ticks": _count, "seconds": _number,
        "players": _count, "msptSamples": _samples, "isNew": _flag, "isGone": _flag,
    },
    "rigs": {
        "step": _count, "rigId": _text, "kind": _text, "site": _text,
        "ticks": _count, "count": _count, "periodTicks": _count,
    },
    "os": {"t": _count, "serverCpuCores": _optional, "loadgenCpuCores": _optional},
}
ROW_KEYS = {"players": ("step", "bucket", "player"), "regions": ("step", "bucket", "regionId"), "rigs": ("step", "rigId")}


def read_rows(path: Path, kind: str, failed_run: bool, problems: list[str]) -> list[dict]:
    try:
        raw = Path(path).read_bytes()
    except FileNotFoundError:
        problems.append(f"缺少 {path.name}")
        return []
    except OSError:
        problems.append(f"讀不到 {path.name}")
        return []
    lines = raw.split(b"\n")
    tail = lines.pop()
    if tail and not failed_run:
        # 只有 failed 的 run 允許最後一行被截斷
        problems.append(f"{path.name} 最後一行不完整")
    rows, seen, bad = [], set(), 0
    fields, keys = ROW_FIELDS[kind], ROW_KEYS.get(kind)
    for line in lines:
        try:
            row = parse_json(line.decode("utf-8"))
            ok = all(name in row and check(row[name]) for name, check in fields.items())
        except (ValueError, TypeError, RecursionError):
            ok = False
        if not ok:
            bad += 1
            continue
        if keys:
            ident = tuple(row[k] for k in keys)
            if ident in seen:
                bad += 1
                continue
            seen.add(ident)
        rows.append(row)
    if bad:
        problems.append(f"{path.name} 有 {bad} 行格式錯誤或重複")
    return rows


def resolve_params(scenario: dict, variant: int) -> dict:
    return {**scenario["params"], **scenario["variants"][variant]}


def load_comparison(directory: Path) -> dict:
    """回傳 {"dir", "comparison", "runs"}；不可比較時丟出 Incompatible。"""
    directory = Path(directory)
    comparison = read_json(directory / "comparison.json")
    if comparison is None:
        raise Incompatible(f"讀不到合格的 comparison.json：{directory.name}")
    if comparison.get("schemaVersion") != SCHEMA_VERSION:
        raise Incompatible(f"comparison.json 的 schemaVersion 是 {comparison.get('schemaVersion')!r}，只支援 {SCHEMA_VERSION}")
    try:
        scenario = comparison["scenario"]
        ladder = scenario["steps"]
        order = comparison["stepOrder"]
        if scenario["id"] not in ("S1b", "S2", "S3", "S8") or sorted(order) != list(range(len(ladder))):
            raise Incompatible("情境代號不支援，或 stepOrder 不是 steps 的排列")
        if scenario.get("schemaVersion", SCHEMA_VERSION) != SCHEMA_VERSION:
            raise Incompatible("scenario 的 schemaVersion 不同")
        arms = {a["arm"]: a for a in comparison["arms"]}
        runs = [_load_run(directory, comparison, arms, entry) for entry in comparison["runs"]]
    except (KeyError, TypeError, IndexError, AttributeError) as error:
        raise Incompatible(f"comparison.json 或 run.json 缺少必要欄位：{error!r}") from error
    worlds = {(r["variant"], r["info"]["scenario"].get("worldSha256")) for r in runs if r["info"]}
    if len(worlds) != len({variant for variant, _ in worlds}):
        raise Incompatible("同一個 variant 的 run 用了不同的黃金世界（worldSha256 不同）")
    return {"dir": directory, "comparison": comparison, "runs": runs}


def _check_compatible(comparison: dict, arms: dict, entry: dict, info: dict) -> None:
    run_id, scenario = entry["runId"], comparison["scenario"]
    if info.get("schemaVersion") != comparison["schemaVersion"]:
        raise Incompatible(f"{run_id} 的 schemaVersion 是 {info.get('schemaVersion')!r}，與比較的 {comparison['schemaVersion']} 不同")
    recorded = info["scenario"]
    if recorded["id"] != scenario["id"] or recorded["version"] != scenario["version"]:
        raise Incompatible(
            f"{run_id} 是 {recorded['id']} 版本 {recorded['version']}，比較的是 {scenario['id']} 版本 {scenario['version']}"
        )
    if recorded["params"] != resolve_params(scenario, entry["variantIndex"]):
        raise Incompatible(f"{run_id} 的情境參數與 comparison.json 不同")
    if info["server"]["jarSha256"] != arms[entry["arm"]]["jarSha256"]:
        raise Incompatible(f"{run_id} 的 jar 與 arm {entry['arm']} 登記的不同")
    if info["timing"]["measureSeconds"] != scenario["timing"]["measureSeconds"]:
        raise Incompatible(f"{run_id} 的量測秒數與情境不同")


def _load_run(directory: Path, comparison: dict, arms: dict, entry: dict) -> dict:
    run_id = entry["runId"]
    if not isinstance(run_id, str) or Path(run_id).name != run_id or run_id in ("", ".", ".."):
        raise Incompatible(f"runId 不合法：{run_id!r}")
    folder = directory / "runs" / run_id
    run = {
        "id": run_id, "arm": entry["arm"], "pair": entry["pairIndex"], "attempt": entry["attempt"],
        "variant": entry["variantIndex"], "planned": entry["status"], "status": entry["status"],
        "info": None, "summary": None, "correctness": None, "reasons": [], "problems": [],
        "dir": folder, "unsettled": 0,
    }
    info = read_json(folder / "run.json")
    if info is None:
        if entry["status"] in ("valid", "invalid", "failed"):
            run["problems"].append("缺少或無法讀取 run.json")
            run["status"] = "failed" if entry["status"] == "failed" else "unreadable"
        return run
    _check_compatible(comparison, arms, entry, info)
    run["info"] = info
    recorded = info["validity"]["status"]
    # 兩份紀錄不一致時取較嚴重的一方
    severity = {"failed": 3, "invalid": 2, "valid": 1}
    run["status"] = max(recorded, entry["status"], key=lambda s: severity.get(s, 0))
    if recorded != entry["status"]:
        run["problems"].append(f"comparison.json 記為 {entry['status']}，run.json 記為 {recorded}")
    run["reasons"] = list(info["validity"]["reasons"])
    _summarize(run, comparison)
    return run


def _usable_correctness(value: dict, run_id: str) -> bool:
    checks = value.get("checks")
    return (
        value.get("runId") == run_id
        and value.get("status") in ("pass", "fail", "inconclusive")
        and isinstance(checks, dict)
        and all(c is None or isinstance(c, dict) for c in checks.values())
    )


def _summarize(run: dict, comparison: dict) -> None:
    info, scenario, order = run["info"], comparison["scenario"], comparison["stepOrder"]
    sid, ladder, folder = scenario["id"], scenario["steps"], run["dir"]
    bucket_seconds = info["timing"]["bucketSeconds"]
    buckets = info["timing"]["measureSeconds"] // bucket_seconds
    failed = run["status"] == "failed"
    problems: list[str] = []
    players = read_rows(folder / "players.ndjson", "players", failed, problems)
    regions = read_rows(folder / "regions.ndjson", "regions", failed, problems)
    rigs = read_rows(folder / "rigs.ndjson", "rigs", failed, problems) if sid in ("S3", "S8") else []
    os_rows = read_rows(folder / "os.ndjson", "os", failed, []) if (folder / "os.ndjson").exists() else []
    gc = None
    try:
        gc = metrics.parse_gc_log(
            (folder / "gc.log").read_text(encoding="utf-8", errors="replace"), info["timing"]["t0UnixMs"]
        )
    except OSError:
        pass

    with_data = {r["step"] for r in players} | {r["step"] for r in regions}
    steps, measured = [], {}
    for recorded in info["steps"]:
        index = recorded["step"]
        if not 0 <= index < len(order):
            raise Incompatible(f"{run['id']} 的 step {index} 超出 stepOrder")
        if recorded["params"] != ladder[order[index]]:
            raise Incompatible(f"{run['id']} 的 step {index} 參數與 stepOrder 不符")
        if recorded["status"] == "measured":
            measured[index] = recorded
            if recorded["settled"] is False:
                run["unsettled"] += 1
        if recorded["status"] == "measured" or index in with_data:
            steps.append({
                "step": index, "buckets": buckets,
                "measureStartT": recorded["measureStartT"], "measureEndT": recorded["measureEndT"],
            })
    groups = info["load"]["groups"]
    params = info["scenario"]["params"]
    results = metrics.summarize_steps(
        sid, groups, steps, players, regions, rigs, os_rows, gc, metrics.expected_rigs(params, groups)
    )
    by_ladder = {order[r["step"]]: r for r in results if r["step"] in measured}
    correctness = read_json(folder / "correctness.json") if sid in ("S3", "S8") else None
    if correctness is not None and not _usable_correctness(correctness, run["id"]):
        problems.append("correctness.json 內容不合格或 runId 不符")
        correctness = None
    run["correctness"] = correctness
    run["summary"] = {
        "schemaVersion": SCHEMA_VERSION,
        "runId": run["id"],
        "scenarioId": sid,
        "steps": results,
        "derived": metrics.derived(sid, ladder, by_ladder),
        "correctness": None if correctness is None else {
            "status": correctness["status"],
            "failedChecks": [
                name for name, check in correctness["checks"].items()
                if check is not None and check.get("status") != "pass"
            ],
        },
    }
    run["byLadder"] = by_ladder
    if run["status"] == "valid":
        if len(measured) != len(ladder):
            problems.append("有 step 沒量完")
        empty = sum(1 for r in by_ladder.values() if r["metrics"]["perceivedTps"] is None)
        if empty:
            problems.append(f"{empty} 個 step 沒有任何合格的玩家資料")
    run["problems"] += problems
    # 資料毀損的 run 不能拿來算配對差
    run["corrupt"] = any("格式錯誤" in p or "不完整" in p for p in problems)
