"""METRICS.md 公式的最小參考實作，只用來核對手算案例。

報表工具必須自行實作，再用 metrics-cases/ 核對；不要直接匯入這個檔案。
"""

from __future__ import annotations

import math
from statistics import fmean, median

BUCKET_SECONDS = 5
MIN_SECONDS = BUCKET_SECONDS / 2
RANKS = (1, 5, 10, 20)


def tps(row: dict) -> float:
    return min(20.0, row["ticks"] / row["seconds"])


def eligible(row: dict) -> bool:
    return row["seconds"] >= MIN_SECONDS


def nearest_rank(values: list[float], pct: float):
    ordered = sorted(values)
    return ordered[max(1, math.ceil(pct / 100 * len(ordered))) - 1] if ordered else None


def mspt_summary(rows: list[dict]) -> dict:
    keys = ("msptP50", "msptP95", "msptP99", "msptMax")
    samples = [v for r in rows if r["msptSamples"] is not None for v in r["msptSamples"]]
    if not samples or any(r["msptSamples"] is None for r in rows):
        return dict.fromkeys(keys)
    return dict(zip(keys, (*(nearest_rank(samples, p) for p in (50, 95, 99)), max(samples))))


def mean_or_none(values: list[float]):
    return fmean(values) if values else None


def worst_group(per_bucket: list[list[float]], expected: int) -> dict:
    out = {"rank": {}, "meanOfWorst": {}, "min": min((v[0] for v in per_bucket if v), default=None)}
    for k in RANKS:
        usable = [v for v in per_bucket if len(v) >= k]
        enough = 2 * len(usable) >= expected
        out["rank"][str(k)] = median(v[k - 1] for v in usable) if enough and usable else None
        out["meanOfWorst"][str(k)] = median(fmean(v[:k]) for v in usable) if enough and usable else None
    return out


def player_metrics(players: list[dict], buckets: range) -> dict:
    means, lagged = [], []
    for b in buckets:
        values = [tps(p) for p in players if p["bucket"] == b and eligible(p)]
        if values:
            means.append(fmean(values))
            lagged.append(sum(v < 15 for v in values) / len(values))
    return {"perceivedTps": mean_or_none(means), "perceivedTpsMedian": median(means) if means else None,
            "laggedPlayerRatio": mean_or_none(lagged), "buckets": len(means)}


def rig_ok(rig: dict, players: list[dict], members: set[str]) -> bool:
    totals: dict[str, int] = {}
    for p in players:
        if p["player"] in members:
            totals[p["player"]] = totals.get(p["player"], 0) + p["ticks"]
    if not totals or rig["ticks"] < 0.9 * median(totals.values()):
        return False
    return abs(rig["count"] * rig["periodTicks"] - rig["ticks"]) <= rig["periodTicks"]


def step_summary(step: int, expected: int, group_order: list[str], groups: dict[str, set[str]], players, regions, rigs) -> dict:
    players = [p for p in players if p["step"] == step]
    regions = [r for r in regions if r["step"] == step]
    buckets = range(expected)
    good = {(r["bucket"], r["regionId"]): r for r in regions if eligible(r)}
    by_region, all_sorted, occupied_sorted = [], [], []
    for b in buckets:
        joined = [tps(good[b, p["regionId"]]) for p in players if p["bucket"] == b and eligible(p) and (b, p["regionId"]) in good]
        if joined:
            by_region.append(fmean(joined))
        rows = [r for (rb, _), r in good.items() if rb == b]
        all_sorted.append(sorted(tps(r) for r in rows))
        occupied_sorted.append(sorted(tps(r) for r in rows if r["players"] > 0))
    overall = player_metrics(players, buckets)

    group_out = {}
    for name in group_order:
        members = [p for p in players if p["player"] in groups[name]]
        used = {(p["bucket"], p["regionId"]) for p in members if eligible(p)}
        m = player_metrics(members, buckets)
        m.pop("buckets")
        group_out[name] = {**m, **mspt_summary([good[k] for k in used if k in good])}

    states = []
    for b in buckets:
        a, c = ({p["regionId"] for p in players if p["bucket"] == b and eligible(p) and p["player"] in groups[n]} for n in group_order[:2])
        if a and c:
            states.append("merged" if a & c else "separated")
    here = [r for r in rigs if r["step"] == step]
    return {
        "step": step,
        "buckets": {"expected": expected, "players": overall["buckets"],
                    "regionsWithPlayers": sum(bool(v) for v in occupied_sorted), "regionsAll": sum(bool(v) for v in all_sorted)},
        "metrics": {"perceivedTps": overall["perceivedTps"], "perceivedTpsByRegion": mean_or_none(by_region),
                    "laggedPlayerRatio": overall["laggedPlayerRatio"],
                    "worstRegionTps": {"withPlayers": worst_group(occupied_sorted, expected), "all": worst_group(all_sorted, expected)}},
        "groups": group_out,
        "aux": {**mspt_summary([r for r in good.values() if r["players"] > 0]),
                "regionCountMedian": median(len(v) for v in all_sorted) if any(all_sorted) else None,
                "regionsCreated": sum(r["isNew"] for r in regions), "regionsGone": sum(r["isGone"] for r in regions)},
        "outcome": {"separationState": None if not states else states[0] if len(set(states)) == 1 else "mixed",
                    "merges": sum(p == "separated" and c == "merged" for p, c in zip(states, states[1:])),
                    "splits": sum(p == "merged" and c == "separated" for p, c in zip(states, states[1:])),
                    "rigsPass": all(rig_ok(r, players, groups[r["site"]]) for r in here) if here else None},
    }


def prefix_extreme(items: list[tuple[int, bool]], descending: bool):
    """依序走訪，回傳第一個不合格之前的最後一個值。"""
    last = None
    for value, ok in sorted(items, reverse=descending):
        if not ok:
            break
        last = value
    return last


def derive(scenario_id: str, params: dict[int, dict], steps: list[dict]) -> dict:
    out = {"separation": None, "maxEntityCount": None, "fullSpeedDistanceChunks": None}
    if scenario_id == "S1b":
        out["separation"] = {}
        for direction in ("approach", "retreat"):
            rows = [(params[s["step"]]["separationChunks"], s["outcome"]["separationState"]) for s in steps if params[s["step"]]["direction"] == direction]
            out["separation"][direction] = {
                "minSeparatedChunks": prefix_extreme([(d, state == "separated") for d, state in rows], True),
                "maxMergedChunks": max((d for d, state in rows if state != "separated"), default=None)}
    elif scenario_id == "S2":
        out["maxEntityCount"] = {
            str(limit): prefix_extreme([(params[s["step"]]["entityCount"], (s["groups"]["hotspot"]["perceivedTps"] or 0) >= limit) for s in steps], False)
            for limit in (15, 19.5)}
    elif scenario_id == "S3":
        out["fullSpeedDistanceChunks"] = prefix_extreme(
            [(params[s["step"]]["separationChunks"], (s["groups"]["neighbor"]["perceivedTpsMedian"] or 0) >= 19.5 and s["outcome"]["rigsPass"] is True) for s in steps], True)
    return out


def summarize(scenario_id: str, step_defs: list[dict], load_groups: list[dict], players, regions, rigs) -> dict:
    order = [g["name"] for g in load_groups]
    groups = {g["name"]: {f"b{i:04d}" for i in range(g["firstBot"], g["firstBot"] + g["count"])} for g in load_groups}
    steps = [step_summary(d["step"], d["buckets"], order, groups, players, regions, rigs) for d in step_defs]
    return {"steps": steps, "derived": derive(scenario_id, {d["step"]: d["params"] for d in step_defs}, steps)}
