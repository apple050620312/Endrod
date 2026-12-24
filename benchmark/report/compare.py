"""成對比較與判定。"""

from __future__ import annotations

from collections import Counter
from statistics import median

import load
import stats
from catalog import ALPHA, INF, METRICS, MIN_PAIRS, SCENARIO_METRICS, dump, paired_runs, run_value, usable


def compare_metric(metric, loaded: dict, arm_a: str, arm_b: str, variant: int, step, resamples: int):
    comparison = loaded["comparison"]
    sid, ladder = comparison["scenario"]["id"], comparison["scenario"]["steps"]
    pairs, dropped = paired_runs(loaded["runs"], arm_a, arm_b, variant)
    rows, censored, missing = [], Counter(), 0
    for pair, run_a, run_b in pairs:
        (kind_a, a), (kind_b, b) = (run_value(metric, r, step, sid, ladder) for r in (run_a, run_b))
        if "missing" in (kind_a, kind_b):
            missing += 1
        elif "beyond" in (kind_a, kind_b):
            censored.update(arm for arm, kind in ((arm_a, kind_a), (arm_b, kind_b)) if kind == "beyond")
        else:
            rows.append({"pair": pair, "baseline": a, "value": b})

    values = {}
    for arm in (arm_a, arm_b):
        collected = []
        for run in loaded["runs"]:
            if run["arm"] == arm and run["variant"] == variant and usable(run):
                kind, value = run_value(metric, run, step, sid, ladder)
                if kind != "missing":
                    collected.append({"runId": run["id"], "value": value})
        values[arm] = collected

    def arm_median(arm, paired_key):
        # 有配對時只看配對到的 run；否則看這個版本全部可用的值
        source = [r[paired_key] for r in rows] if rows else [v["value"] for v in values[arm]]
        return stats.censored_median(source, metric.beyond or INF)[0]

    differences = [r["value"] - r["baseline"] for r in rows]
    median_a, median_b = arm_median(arm_a, "baseline"), arm_median(arm_b, "value")
    difference = median(differences) if differences else None
    seed = f"{comparison['seed']}|{metric.key}|{arm_b}|{variant}|{step}"
    return {
        "metric": metric.key,
        "label": metric.label,
        "unit": metric.unit,
        "better": "higher" if metric.better > 0 else "lower",
        "arm": arm_b,
        "baseline": arm_a,
        "variant": variant,
        "step": step,
        "stepParams": None if step is None else ladder[step],
        "n": len(rows),
        "medianBaseline": median_a,
        "median": median_b,
        "differenceMedian": difference,
        "ci95": stats.bootstrap_median_ci(differences, seed, resamples),
        "percentChange": None if difference is None or not median_a else 100 * difference / median_a,
        "pairs": rows,
        "values": values,
        "beyondRange": dict(censored),
        "pairsMissingData": missing,
        "pairsDropped": dropped,
        "p": None,
        "pHolm": None,
        "verdict": None,
        "verdictText": None,
        "unmetConditions": [],
    }


def _all_zero(entry) -> bool:
    values = [v["value"] for arm in entry["values"].values() for v in arm]
    return entry["metric"] == "laggedPlayerRatio" and bool(values) and not any(values)


def _significant(entry) -> bool:
    ci = entry["ci95"]
    return entry["pHolm"] is not None and entry["pHolm"] < ALPHA and ci is not None and (ci[0] > 0 or ci[1] < 0)


def judge(entries: list, level: str, incomplete: bool, noise: dict, s8: dict, failed: Counter, keys: dict) -> None:
    """就地填入 p、pHolm 與 verdict。entries 是同一個校正家族。"""
    eligible = []
    for entry in entries:
        if incomplete:
            entry["verdict"], entry["verdictText"] = "incomplete", "不能下結論：比較尚未跑完"
        elif _all_zero(entry):
            count = sum(len(v) for v in entry["values"].values())
            entry["verdict"] = "no_lag"
            entry["verdictText"] = f"兩邊都沒有 TPS 過低的情況（0／{count} 次），檢定沒有意義"
        elif level not in ("full", "aa"):
            entry["verdict"], entry["verdictText"] = "direction_only", f"不能下結論：{level} 級只看方向"
        elif entry["n"] < MIN_PAIRS:
            entry["verdict"] = "insufficient"
            entry["verdictText"] = f"不能下結論：只有 {entry['n']} 對可用資料，至少需要 {MIN_PAIRS} 對"
        elif all(round(r["value"] - r["baseline"], 9) == 0 for r in entry["pairs"]):
            # 這種檢定不管怎樣都不會顯著，不計入校正家族
            entry["verdict"] = "identical"
            entry["verdictText"] = f"{entry['n']} 對的兩邊數值都相同，沒有差異可檢定"
        else:
            entry["p"] = stats.wilcoxon_signed_rank([r["value"] - r["baseline"] for r in entry["pairs"]])
            eligible.append(entry)

    for entry, adjusted in zip(eligible, stats.holm([e["p"] for e in eligible])):
        entry["pHolm"] = adjusted

    for entry in eligible:
        smallest = min(1.0, 2.0 ** (1 - entry["n"]) * len(eligible))
        if smallest >= ALPHA:
            entry["verdict"] = "insufficient"
            entry["verdictText"] = (
                f"不能下結論：本次有 {len(eligible)} 項檢定，{entry['n']} 對在多重比較校正後不可能達到顯著"
            )
        else:
            _judge_tested(entry, level, noise, s8, failed, keys)


def _judge_tested(entry, level, noise, s8, failed, keys) -> None:
    arm, difference = entry["arm"], entry["differenceMedian"]
    if level == "aa":
        if _significant(entry):
            entry["verdict"], entry["verdictText"] = "aa_bias", "A/A 出現顯著差異：環境或流程有偏差"
        else:
            entry["verdict"], entry["verdictText"] = "aa_ok", "A/A 沒有測到差異（符合預期）"
        return
    if not _significant(entry):
        entry["verdict"], entry["verdictText"] = "no_difference", "沒有測到差異（不代表兩者相同）"
        return
    better = difference * METRICS[entry["metric"]].better > 0
    threshold = noise.get(keys[id(entry)])
    if threshold is not None and abs(difference) <= threshold:
        entry["verdict"] = "within_noise"
        entry["verdictText"] = "差異沒有超過 A/A 測出的雜訊"
        return
    if not better:
        entry["verdict"] = "regressed"
        suffix = "" if threshold is not None else "（尚未和 A/A 雜訊比較）"
        entry["verdictText"] = f"{arm} 退步{suffix}"
        return
    unmet = []
    if threshold is None:
        unmet.append("沒有可用的 A/A 雜訊資料")
    if s8.get(arm) != "pass":
        unmet.append("同一個 jar 的 S8 沒有通過" if s8.get(arm) == "fail" else "沒有同一個 jar 通過 S8 的資料")
    if failed[arm]:
        unmet.append(f"{arm} 有 {failed[arm]} 次失敗的 run")
    entry["unmetConditions"] = unmet
    if unmet:
        entry["verdict"] = "better_unconfirmed"
        entry["verdictText"] = f"{arm} 的數字較好，但還不能宣稱改善：" + "；".join(unmet)
    else:
        entry["verdict"], entry["verdictText"] = "improved", f"{arm} 改善"


def noise_key(comparison: dict, entry: dict) -> tuple:
    scenario = comparison["scenario"]
    return (
        entry["metric"],
        dump(load.resolve_params(scenario, entry["variant"])),
        dump(entry["stepParams"]),
    )


def is_incomplete(loaded: dict) -> bool:
    comparison = loaded["comparison"]
    if any(r["status"] in ("planned", "running", "unreadable") for r in loaded["runs"]):
        return True
    return {r["pair"] for r in loaded["runs"]} != set(range(comparison["pairs"]))


def family(loaded: dict, keys_wanted: list, resamples: int) -> list:
    comparison = loaded["comparison"]
    scenario = comparison["scenario"]
    baseline = comparison["arms"][0]["arm"]
    entries = []
    for arm in comparison["arms"][1:]:
        for key in keys_wanted:
            metric = METRICS[key]
            for variant in range(len(scenario["variants"])):
                steps = [None] if metric.per_run else range(len(scenario["steps"]))
                for step in steps:
                    entries.append(compare_metric(metric, loaded, baseline, arm["arm"], variant, step, resamples))
    return entries


def same_contract(mine: dict, theirs: dict, option: str) -> None:
    if theirs["schemaVersion"] != mine["schemaVersion"]:
        raise load.Incompatible(f"{option} 的 schemaVersion 不同")
    if theirs["scenario"]["id"] == mine["scenario"]["id"] and theirs["scenario"]["version"] != mine["scenario"]["version"]:
        raise load.Incompatible(f"{option} 的 scenario.version 不同")


def aa_noise(current: dict, other: dict, resamples: int):
    """回傳 ({noise key: 門檻}, [說明])。門檻取 A/A 配對差信賴區間離 0 較遠的一端。"""
    mine, theirs = current["comparison"], other["comparison"]
    if theirs["level"] != "aa":
        raise load.Incompatible("--aa 指定的比較不是 aa 級")
    same_contract(mine, theirs, "--aa")
    scenarios = [(c["scenario"]["id"], dump(c["scenario"]["params"])) for c in (mine, theirs)]
    if scenarios[0] != scenarios[1]:
        raise load.Incompatible("A/A 的情境或參數和本次比較不同，雜訊不能套用")
    wanted = [k for k in mine["primaryMetrics"] if k in METRICS]
    wanted += [k for k in SCENARIO_METRICS[mine["scenario"]["id"]] if k not in wanted]
    entries = family(other, wanted, resamples)
    keys = {id(e): noise_key(theirs, e) for e in entries}
    judge(entries, "aa", is_incomplete(other), {}, {}, Counter(), keys)
    noise, notes, biased, wide = {}, [], 0, 0
    for entry in entries:
        ci = entry["ci95"]
        if entry["verdict"] == "aa_bias":
            biased += 1
        elif entry["n"] >= MIN_PAIRS and ci is not None and entry["verdict"] != "incomplete":
            noise[keys[id(entry)]] = max(abs(ci[0]), abs(ci[1]))
            if entry["medianBaseline"] and ci[1] - ci[0] > 0.1 * abs(entry["medianBaseline"]):
                wide += 1
    if biased:
        notes.append(f"A/A 有 {biased} 項出現顯著差異，這些項目的雜訊資料不採用；先找出偏差來源。")
    if wide:
        notes.append(f"A/A 有 {wide} 項的信賴區間寬度超過中位數的 10%，建議先改善測試環境。")
    if not noise:
        notes.append("A/A 沒有任何項目有足夠的對數，無法當成雜訊門檻。")
    return noise, notes
