"""單一 run 的指標計算。公式依 ../contract/METRICS.md。

沒有資料一律回傳 None，不補 0 也不補 20。
"""

from __future__ import annotations

import math
import re
from collections import defaultdict
from datetime import datetime
from statistics import median

TPS_CAP = 20.0
MIN_SECONDS = 2.5
LAG_TPS = 15.0
RANKS = (1, 5, 10, 20)
FULL_SPEED_TPS = 19.5
FROZEN_RATIO = 0.9
MAX_ENTITY_THRESHOLDS = {"15": 15.0, "19.5": 19.5}


def mean(values):
    return math.fsum(values) / len(values) if values else None


def median_or_none(values):
    return median(values) if values else None


def nearest_rank(values, percent: int):
    """values 不必先排序；percent 是整數，避免浮點誤差讓名次多一名。"""
    if not values:
        return None
    ordered = sorted(values)
    return ordered[max(1, (percent * len(ordered) + 99) // 100) - 1]


def qualified(row) -> bool:
    return row["seconds"] >= MIN_SECONDS


def tps(row) -> float:
    return min(TPS_CAP, row["ticks"] / row["seconds"])


def _mspt(samples):
    """samples 為 None 代表要合併的行之中有缺樣本來源的，整組不計。"""
    if not samples:
        return dict.fromkeys(("msptP50", "msptP95", "msptP99", "msptMax"))
    ordered = sorted(samples)
    return {
        "msptP50": nearest_rank(ordered, 50),
        "msptP95": nearest_rank(ordered, 95),
        "msptP99": nearest_rank(ordered, 99),
        "msptMax": ordered[-1],
    }


def _merge_samples(rows):
    merged = []
    for row in rows:
        if row["msptSamples"] is None:
            return None
        merged.extend(row["msptSamples"])
    return merged


def _player_series(by_bucket, names=None):
    """回傳 (各格平均 TPS, 各格卡頓比例)，只含有合格玩家的格。"""
    perceived, lagged = [], []
    for bucket in sorted(by_bucket):
        values = [tps(r) for r in by_bucket[bucket] if qualified(r) and (names is None or r["player"] in names)]
        if values:
            perceived.append(mean(values))
            lagged.append(sum(v < LAG_TPS for v in values) / len(values))
    return perceived, lagged


def _worst(bucket_values: list[list[float]], expected: int):
    ranks, means = {}, {}
    for k in RANKS:
        usable = [v for v in bucket_values if len(v) >= k]
        enough = bool(usable) and len(usable) * 2 >= expected
        ranks[str(k)] = median([v[k - 1] for v in usable]) if enough else None
        means[str(k)] = median([math.fsum(v[:k]) / k for v in usable]) if enough else None
    firsts = [v[0] for v in bucket_values if v]
    return {"rank": ranks, "meanOfWorst": means, "min": min(firsts) if firsts else None}


def _separation(by_bucket, first: set, second: set):
    states = []
    for bucket in sorted(by_bucket):
        rows = [r for r in by_bucket[bucket] if qualified(r)]
        a = {r["regionId"] for r in rows if r["player"] in first}
        b = {r["regionId"] for r in rows if r["player"] in second}
        if a and b:
            states.append("separated" if a.isdisjoint(b) else "merged")
    state = None if not states else (states[0] if len(set(states)) == 1 else "mixed")
    merges = sum((p, c) == ("separated", "merged") for p, c in zip(states, states[1:]))
    splits = sum((p, c) == ("merged", "separated") for p, c in zip(states, states[1:]))
    return {"separationState": state, "merges": merges, "splits": splits}


def evaluate_rigs(rigs, player_rows, group_members: dict, expected: dict | None):
    """回傳一個 step 的裝置失敗清單 [(rigId, 原因)]。

    expected 是 {(kind, site): 應有數量}；None 代表不檢查缺漏。
    """
    ticks = defaultdict(int)
    for row in player_rows:
        ticks[row["player"]] += row["ticks"]
    failures, seen = [], defaultdict(set)
    for rig in rigs:
        seen[(rig["kind"], rig["site"])].add(rig["rigId"])
        totals = [ticks[p] for p in group_members.get(rig["site"], ()) if p in ticks]
        n, count, period = rig["ticks"], rig["count"], rig["periodTicks"]
        # 沒有玩家資料時無法判斷裝置是否停住，不能算通過
        if not totals or n < FROZEN_RATIO * median(totals):
            failures.append((rig["rigId"], "frozen"))
        elif abs(count * period - n) > period:
            failures.append((rig["rigId"], "count_mismatch"))
    for (kind, site), number in (expected or {}).items():
        present = seen[(kind, site)]
        for index in range(number):
            if len(present) >= number:
                break
            rig_id = f"{kind}-{site}-{index:02d}"
            if rig_id not in present:
                present.add(rig_id)
                failures.append((rig_id, "missing"))
    return failures


def group_members(groups: list[dict]) -> dict:
    return {g["name"]: [f"b{i:04d}" for i in range(g["firstBot"], g["firstBot"] + g["count"])] for g in groups}


def expected_rigs(params: dict, groups: list[dict]) -> dict | None:
    rigs = params.get("rigs")
    if not rigs:
        return None
    return {
        (kind, group["name"]): rigs[key]
        for group in groups[:2]
        for kind, key in (("clock", "clocksPerSite"), ("hopper", "hoppersPerSite"))
    }


def _index(rows):
    out = defaultdict(lambda: defaultdict(list))
    for row in rows:
        out[row["step"]][row["bucket"]].append(row)
    return out


def summarize_steps(scenario_id, groups, steps, players, regions, rigs=(), os_rows=(), gc=None, rigs_expected=None):
    """steps：[{step, buckets, measureStartT?, measureEndT?}]。回傳 summary.json 的 steps。"""
    player_index, region_index = _index(players), _index(regions)
    rig_index = defaultdict(list)
    for rig in rigs:
        rig_index[rig["step"]].append(rig)
    members = group_members(groups)
    has_rigs = scenario_id in ("S3", "S8")
    return [
        _summarize_step(
            step,
            members,
            {b: v for b, v in player_index.get(step["step"], {}).items() if b < step["buckets"]},
            {b: v for b, v in region_index.get(step["step"], {}).items() if b < step["buckets"]},
            rig_index.get(step["step"], []) if has_rigs else None,
            os_rows,
            gc,
            rigs_expected,
        )
        for step in steps
    ]


def _summarize_step(step, members, players, regions, rigs, os_rows, gc, rigs_expected):
    expected = step["buckets"]
    region_rows = {b: [r for r in regions[b] if qualified(r)] for b in sorted(regions)}
    lookup = {b: {r["regionId"]: r for r in rows} for b, rows in region_rows.items()}

    perceived, lagged = _player_series(players)
    by_region = []
    for bucket in sorted(players):
        found = lookup.get(bucket, {})
        values = [tps(found[r["regionId"]]) for r in players[bucket] if qualified(r) and r["regionId"] in found]
        if values:
            by_region.append(mean(values))

    all_tps = [sorted(map(tps, rows)) for rows in region_rows.values() if rows]
    with_players = [sorted(tps(r) for r in rows if r["players"] > 0) for rows in region_rows.values()]
    with_players = [v for v in with_players if v]

    groups = {}
    for name, names in members.items():
        names = set(names)
        series, lag = _player_series(players, names)
        used = []
        for bucket in sorted(players):
            ids = {r["regionId"] for r in players[bucket] if qualified(r) and r["player"] in names}
            used.extend(lookup.get(bucket, {}).get(i) for i in sorted(ids))
        groups[name] = {
            "perceivedTps": mean(series),
            "perceivedTpsMedian": median_or_none(series),
            "laggedPlayerRatio": mean(lag),
            **_mspt(_merge_samples([r for r in used if r is not None])),
        }

    busy = [r for rows in region_rows.values() for r in rows if r["players"] > 0]
    every_region = [r for rows in regions.values() for r in rows]
    aux = {
        **_mspt(_merge_samples(busy)),
        **_gc_metrics(gc, step),
        "serverCpuCores": _window_mean(os_rows, step, "serverCpuCores"),
        "loadgenCpuCores": _window_mean(os_rows, step, "loadgenCpuCores"),
        "regionCountMedian": median([len(rows) for rows in region_rows.values()]) if any(region_rows.values()) else None,
        "regionsCreated": sum(1 for r in every_region if r["isNew"]),
        "regionsGone": sum(1 for r in every_region if r["isGone"]),
    }

    names = list(members)
    separation = (
        _separation(players, set(members[names[0]]), set(members[names[1]]))
        if len(names) >= 2
        else {"separationState": None, "merges": 0, "splits": 0}
    )
    rigs_pass = None
    if rigs is not None:
        all_player_rows = [r for rows in players.values() for r in rows]
        has_any = bool(rigs) or bool(rigs_expected)
        rigs_pass = has_any and not evaluate_rigs(rigs, all_player_rows, members, rigs_expected)

    return {
        "step": step["step"],
        "buckets": {
            "expected": expected,
            "players": len(perceived),
            "regionsWithPlayers": len(with_players),
            "regionsAll": len(all_tps),
        },
        "metrics": {
            "perceivedTps": mean(perceived),
            "perceivedTpsByRegion": mean(by_region),
            "laggedPlayerRatio": mean(lagged),
            "worstRegionTps": {"withPlayers": _worst(with_players, expected), "all": _worst(all_tps, expected)},
        },
        "groups": groups,
        "aux": aux,
        "outcome": {**separation, "rigsPass": rigs_pass},
    }


def _window_mean(os_rows, step, key):
    start, end = step.get("measureStartT"), step.get("measureEndT")
    if start is None or end is None:
        return None
    return mean([r[key] for r in os_rows if start <= r["t"] < end and r[key] is not None])


# ---------------------------------------------------------------- GC 紀錄

_GC_LINE = re.compile(r"^\[(\d{4}-\d\d-\d\dT[\d:.]+(?:Z|[+-]\d\d:?\d\d))\](?:\[[^\]]*\])*?\[(gc[\w,]*) *\] (.*)$")
_GC_PAUSE = re.compile(r"^GC\(\d+\) (?:[yYoO]: )?Pause .*?([\d.]+)ms\s*$")
_GC_HEAP = re.compile(r"(\d+)([KMG])->(\d+)([KMG])\(\d+[KMG]\)")
_UNIT = {"K": 1 / 1024, "M": 1.0, "G": 1024.0}


def parse_gc_log(text: str, t0_unix_ms: int):
    """解析帶 time 修飾詞的 unified logging。認不出任何 GC 行時回傳 None。"""
    pauses, heaps, recognised = [], [], False
    for line in text.splitlines():
        found = _GC_LINE.match(line.strip())
        if not found:
            continue
        stamp, tags, message = found.groups()
        try:
            when = datetime.fromisoformat(stamp.replace("Z", "+00:00"))
        except ValueError:
            continue
        recognised = True
        if tags not in ("gc", "gc,phases"):
            continue
        t = round(when.timestamp() * 1000) - t0_unix_ms
        pause = _GC_PAUSE.match(message)
        if not pause:
            continue
        duration = float(pause[1])
        pauses.append((t - duration, duration))
        heap = _GC_HEAP.search(message)
        if heap:
            heaps.append((t, int(heap[1]) * _UNIT[heap[2]], int(heap[3]) * _UNIT[heap[4]]))
    return {"pauses": pauses, "heaps": sorted(heaps)} if recognised else None


def _gc_metrics(gc, step):
    keys = ("gcPauseP99Ms", "gcPauseTotalMs", "allocationMbPerSec", "heapAfterGcMb")
    start, end = step.get("measureStartT"), step.get("measureEndT")
    if gc is None or start is None or end is None:
        return dict.fromkeys(keys)
    pauses = [d for t, d in gc["pauses"] if start <= t < end]
    heaps, allocated, span = [], 0.0, 0.0
    previous = None
    for t, before, after in gc["heaps"]:
        if start <= t < end:
            heaps.append(after)
            if previous is not None:
                allocated += max(0.0, before - previous[1])
                span += (t - previous[0]) / 1000
        previous = (t, after)
    return {
        "gcPauseP99Ms": nearest_rank(pauses, 99),
        "gcPauseTotalMs": math.fsum(pauses) if pauses else 0.0,
        "allocationMbPerSec": allocated / span if span > 0 else None,
        "heapAfterGcMb": median_or_none(heaps),
    }


# ---------------------------------------------------------------- 跨 step


def _walk(ladder, passes):
    """沿著 ladder 走到第一個不合格為止，回傳最後一個合格的值。"""
    last = None
    for value in ladder:
        if not passes(value):
            break
        last = value
    return last


def derived(scenario_id: str, ladder: list[dict], results: dict) -> dict:
    """ladder：情境所有 step 的參數。results：{ladder 索引: 量完的 step 結果}，缺的視為不合格。"""
    out = {"separation": None, "maxEntityCount": None, "fullSpeedDistanceChunks": None}
    if scenario_id == "S1b":
        separation = {}
        for direction in ("approach", "retreat"):
            state = {
                p["separationChunks"]: results[i]["outcome"]["separationState"] if i in results else None
                for i, p in enumerate(ladder)
                if p["direction"] == direction
            }
            merged = [d for d, s in state.items() if s != "separated"]
            separation[direction] = {
                "minSeparatedChunks": _walk(sorted(state, reverse=True), lambda d: state[d] == "separated"),
                "maxMergedChunks": max(merged, default=None),
            }
        out["separation"] = separation
    elif scenario_id == "S2":
        values = {
            p["entityCount"]: results[i]["groups"].get("hotspot", {}).get("perceivedTps") if i in results else None
            for i, p in enumerate(ladder)
        }
        out["maxEntityCount"] = {
            name: _walk(sorted(values), lambda n: values[n] is not None and values[n] >= limit)
            for name, limit in MAX_ENTITY_THRESHOLDS.items()
        }
    elif scenario_id == "S3":
        steps = {p["separationChunks"]: results.get(i) for i, p in enumerate(ladder)}

        def full_speed(distance):
            step = steps[distance]
            if step is None:
                return False
            value = step["groups"].get("neighbor", {}).get("perceivedTpsMedian")
            return value is not None and value >= FULL_SPEED_TPS and step["outcome"]["rigsPass"] is True

        out["fullSpeedDistanceChunks"] = _walk(sorted(steps, reverse=True), full_speed)
    return out
