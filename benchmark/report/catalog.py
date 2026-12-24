"""可比較的指標清單，以及從一個 run 取值、配對的方法。"""

from __future__ import annotations

import json

MIN_PAIRS = 7
ALPHA = 0.05
INF = float("inf")


class Metric:
    def __init__(self, key, label, better, unit, path, beyond=None):
        self.key, self.label, self.better, self.unit, self.path = key, label, better, unit, path
        self.beyond = beyond  # 只有整個 run 一個值的指標才有：超出階梯範圍時排在哪一端
        self.per_run = key.startswith("derived.")


METRICS = {m.key: m for m in (
    Metric("perceivedTps", "體感 TPS", 1, "TPS", ("metrics", "perceivedTps")),
    Metric("laggedPlayerRatio", "TPS 過低的玩家比例", -1, "ratio", ("metrics", "laggedPlayerRatio")),
    Metric("worstRegionTps.withPlayers.rank.1", "最差 region TPS（有玩家，第 1 名）", 1, "TPS",
           ("metrics", "worstRegionTps", "withPlayers", "rank", "1")),
    Metric("derived.separation.approach.minSeparatedChunks", "最短分離距離（靠近方向）", -1, "區塊",
           ("separation", "approach", "minSeparatedChunks"), INF),
    Metric("derived.separation.retreat.minSeparatedChunks", "最短分離距離（遠離方向）", -1, "區塊",
           ("separation", "retreat", "minSeparatedChunks"), INF),
    Metric("derived.maxEntityCount.15", "守住 TPS 15 的最大實體數", 1, "隻", ("maxEntityCount", "15"), -INF),
    Metric("derived.maxEntityCount.19.5", "守住 TPS 19.5 的最大實體數", 1, "隻", ("maxEntityCount", "19.5"), -INF),
    Metric("derived.fullSpeedDistanceChunks", "鄰居全速且裝置正確的最短距離", -1, "區塊",
           ("fullSpeedDistanceChunks",), INF),
)}

SCENARIO_METRICS = {
    "S1b": ["derived.separation.approach.minSeparatedChunks", "derived.separation.retreat.minSeparatedChunks"],
    "S2": ["derived.maxEntityCount.15", "derived.maxEntityCount.19.5"],
    "S3": ["derived.fullSpeedDistanceChunks"],
    "S8": [],
}


def dig(value, path):
    for key in path:
        value = value.get(key) if isinstance(value, dict) else None
    return value


def dump(value) -> str:
    return json.dumps(value, sort_keys=True)


def present(values) -> list:
    return [v for v in values if v is not None]


def _ladder_complete(sid: str, run: dict, ladder: list) -> bool:
    """階梯上任一級缺資料時，跨 step 的結果不能拿來比較。"""
    results = run["byLadder"]
    if len(results) != len(ladder):
        return False
    for step in results.values():
        if sid == "S1b" and step["outcome"]["separationState"] is None:
            return False
        if sid == "S2" and step["groups"].get("hotspot", {}).get("perceivedTps") is None:
            return False
        if sid == "S3" and step["groups"].get("neighbor", {}).get("perceivedTpsMedian") is None:
            return False
    return True


def run_value(metric: Metric, run: dict, step: int | None, sid: str, ladder: list):
    """回傳 ("value", 數值)、("beyond", None) 或 ("missing", None)。"""
    if metric.per_run:
        if not _ladder_complete(sid, run, ladder):
            return "missing", None
        value = dig(run["summary"]["derived"], metric.path)
        return ("beyond", None) if value is None else ("value", value)
    result = run["byLadder"].get(step)
    value = None if result is None else dig(result, metric.path)
    return ("missing", None) if value is None else ("value", value)


def usable(run: dict) -> bool:
    return run["status"] == "valid" and run["summary"] is not None and not run.get("corrupt")


def paired_runs(runs: list, arm_a: str, arm_b: str, variant: int):
    """每一對取第一個兩邊都可用的 attempt。回傳 ([(pair, runA, runB)], [沒有可用資料的 pair])。"""
    blocks: dict = {}
    for run in runs:
        if run["variant"] == variant:
            blocks.setdefault(run["pair"], {}).setdefault(run["attempt"], {})[run["arm"]] = run
    pairs, dropped = [], []
    for pair in sorted(blocks):
        for attempt in sorted(blocks[pair]):
            block = blocks[pair][attempt]
            if all(arm in block and usable(block[arm]) for arm in (arm_a, arm_b)):
                pairs.append((pair, block[arm_a], block[arm_b]))
                break
        else:
            dropped.append(pair)
    return pairs, dropped
