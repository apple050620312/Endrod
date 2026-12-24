"""各情境問題的回答、正確性判定，以及只做描述的次要指標。"""

from __future__ import annotations

from collections import Counter
from statistics import median

import load
import stats
from catalog import METRICS, SCENARIO_METRICS, dig, present, run_value, usable
from compare import same_contract


def correctness_verdict(runs: list) -> dict:
    """S8 或 S3 單一版本的正確性。只有全部通過才算正確。"""
    statuses, failing = Counter(), set()
    for run in runs:
        status = (run["correctness"] or {}).get("status")
        if status == "fail":
            failing.update(run["summary"]["correctness"]["failedChecks"])
            statuses["fail_invalid" if run["status"] == "invalid" else "fail"] += 1
        elif run["status"] == "valid":
            statuses[status if status in ("pass", "inconclusive") else "missing"] += 1
        elif run["status"] == "failed":
            statuses["failed_run"] += 1
    if statuses["fail"]:
        verdict, text = "fail", "不正確"
    elif statuses["fail_invalid"]:
        verdict, text = "unknown", "無法判定（無效的 run 裡抓到錯誤，需要查清楚）"
    elif statuses["failed_run"]:
        verdict, text = "unknown", "無法判定（有失敗的 run）"
    elif statuses["inconclusive"] or statuses["missing"] or not statuses["pass"]:
        verdict, text = "unknown", "無法判定"
    else:
        verdict, text = "pass", "正確（這次沒有抓到錯誤）"
    return {"verdict": verdict, "text": text, "counts": dict(statuses), "failedChecks": sorted(failing)}


def s8_gate(current: dict, other: dict | None) -> dict:
    """每個 arm 的 jar 是否通過 S8。"""
    if other is None:
        return {}
    if other["comparison"]["scenario"]["id"] != "S8":
        raise load.Incompatible("--s8 指定的比較不是 S8")
    same_contract(current["comparison"], other["comparison"], "--s8")
    out = {}
    for arm in current["comparison"]["arms"]:
        runs = [r for r in other["runs"] if r["info"] and r["info"]["server"]["jarSha256"] == arm["jarSha256"]]
        if runs:
            out[arm["arm"]] = correctness_verdict(runs)["verdict"]
    return out


def _describe_distribution(values: list, beyond: float, unit: str, ladder: list) -> dict:
    """values 是 (kind, 數值)。回傳中位數與一句話。"""
    known = [None if kind == "beyond" else value for kind, value in values if kind != "missing"]
    missing = len(values) - len(known)
    if not known:
        return {"values": [], "beyond": 0, "missing": missing, "median": None, "text": "沒有可用資料"}
    middle, outside = stats.censored_median(known, beyond)
    if unit == "隻" and len(ladder) == 1:
        held = len(known) - outside
        text = f"只量 {ladder[0]:,} 隻一級：{len(known)} 次中 {held} 次守得住"
        if missing:
            text += f"；另有 {missing} 次缺資料"
        return {"values": known, "beyond": outside, "missing": missing, "median": middle, "text": text}
    if unit == "隻":
        if middle is None:
            text = f"低於最小一級 {min(ladder):,} 隻"
        elif middle >= max(ladder):
            text = f"至少 {middle:,.0f} 隻（階梯上限）"
        else:
            text = f"{middle:,.0f} 隻"
    elif middle is None:
        text = f"落在階梯範圍外（大於 {max(ladder)} 區塊仍不成立）"
    elif middle <= min(ladder):
        text = f"不超過 {middle:g} 區塊（階梯下限）"
    else:
        text = f"{middle:g} 區塊"
    if len(known) > 1:
        text += f"（{len(known)} 次{'皆相同' if len(set(known)) == 1 else '的中位數'}）"
    else:
        text += "（1 次）"
    if outside and middle is not None:
        text += f"；其中 {outside} 次落在階梯範圍外"
    if missing:
        text += f"；另有 {missing} 次缺資料"
    return {"values": known, "beyond": outside, "missing": missing, "median": middle, "text": text}


def answers(loaded: dict) -> list:
    comparison = loaded["comparison"]
    scenario = comparison["scenario"]
    sid, ladder = scenario["id"], scenario["steps"]
    out = []
    for variant in range(len(scenario["variants"])):
        params = load.resolve_params(scenario, variant)
        block = {"variant": variant, "offsetChunks": params.get("offsetChunks"), "arms": [], "ladder": []}
        for arm in comparison["arms"]:
            runs = [r for r in loaded["runs"] if r["arm"] == arm["arm"] and r["variant"] == variant]
            good = [r for r in runs if usable(r)]
            entry = {"arm": arm["arm"], "validRuns": len(good), "results": [], "correctness": None,
                     "rigFailedSteps": None, "rigDisagreements": []}
            for key in SCENARIO_METRICS[sid]:
                metric = METRICS[key]
                if sid == "S2":
                    steps = [s["entityCount"] for s in ladder]
                else:
                    wanted = "retreat" if ".retreat." in key else "approach"
                    steps = [s["separationChunks"] for s in ladder if s.get("direction", wanted) == wanted]
                found = _describe_distribution(
                    [run_value(metric, r, None, sid, ladder) for r in good], metric.beyond, metric.unit, steps
                )
                entry["results"].append({"metric": key, "label": metric.label, **found})
            if sid in ("S3", "S8"):
                entry["correctness"] = correctness_verdict(runs)
                entry["rigFailedSteps"] = sum(
                    step["outcome"]["rigsPass"] is False for r in good for step in r["byLadder"].values()
                )
                entry["rigDisagreements"] = [
                    r["id"] for r in good
                    if (r["correctness"] or {}).get("status") == "pass"
                    and any(s["outcome"]["rigsPass"] is False for s in r["byLadder"].values())
                ]
            block["arms"].append(entry)

        for index, step in enumerate(ladder):
            cells = []
            for arm in comparison["arms"]:
                results = [
                    r["byLadder"][index] for r in loaded["runs"]
                    if r["arm"] == arm["arm"] and r["variant"] == variant and usable(r) and index in r["byLadder"]
                ]
                cell = {"arm": arm["arm"], "runs": len(results)}
                if sid == "S1b":
                    cell["states"] = dict(Counter(r["outcome"]["separationState"] or "nodata" for r in results))
                elif sid == "S2":
                    cell["values"] = present(r["groups"].get("hotspot", {}).get("perceivedTps") for r in results)
                elif sid == "S3":
                    cell["values"] = present(r["groups"].get("neighbor", {}).get("perceivedTpsMedian") for r in results)
                    cell["rigsPass"] = sum(r["outcome"]["rigsPass"] is True for r in results)
                cells.append(cell)
            block["ladder"].append({"step": index, "params": step, "arms": cells})
        out.append(block)
    return out


SECONDARY = [
    ("體感 TPS", ("metrics", "perceivedTps"), "TPS"),
    ("體感 TPS（依 region）", ("metrics", "perceivedTpsByRegion"), "TPS"),
    ("TPS 過低的玩家比例", ("metrics", "laggedPlayerRatio"), "ratio"),
    ("最差 region TPS（有玩家，第 1 名）", ("metrics", "worstRegionTps", "withPlayers", "rank", "1"), "TPS"),
    ("MSPT P95（忙碌 region）", ("aux", "msptP95"), "ms"),
    ("MSPT P99（忙碌 region）", ("aux", "msptP99"), "ms"),
    ("伺服器使用的邏輯處理器", ("aux", "serverCpuCores"), "核"),
    ("GC 暫停總和", ("aux", "gcPauseTotalMs"), "ms"),
    ("配置速率", ("aux", "allocationMbPerSec"), "MB/s"),
    ("GC 後 heap", ("aux", "heapAfterGcMb"), "MB"),
    ("region 數（中位數）", ("aux", "regionCountMedian"), "個"),
]


def secondary(loaded: dict) -> list:
    """每個 variant、step、版本的中位數，只做描述，不做檢定。"""
    comparison = loaded["comparison"]
    scenario = comparison["scenario"]
    catalog = SECONDARY + [
        (f"{group['name']} 組{label}", ("groups", group["name"], field), unit)
        for group in scenario["params"]["groups"]
        for field, label, unit in (("perceivedTps", "體感 TPS", "TPS"), ("msptP95", " MSPT P95", "ms"))
    ]
    out = []
    for variant in range(len(scenario["variants"])):
        for index, step in enumerate(scenario["steps"]):
            rows = []
            for label, path, unit in catalog:
                cells = {}
                for arm in comparison["arms"]:
                    found = present(
                        dig(r["byLadder"].get(index), path) for r in loaded["runs"]
                        if r["arm"] == arm["arm"] and r["variant"] == variant and usable(r)
                    )
                    cells[arm["arm"]] = {"median": median(found) if found else None, "n": len(found)}
                rows.append({"label": label, "unit": unit, "arms": cells})
            out.append({"variant": variant, "step": index, "params": step, "rows": rows})
    return out
