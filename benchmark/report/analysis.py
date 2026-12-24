"""把多個 run 彙整成比較結果（report.json 的內容）。"""

from __future__ import annotations

from collections import Counter

import stats
from answers import answers, correctness_verdict, s8_gate, secondary
from catalog import METRICS, MIN_PAIRS, SCENARIO_METRICS, dump, usable
from compare import aa_noise, family, is_incomplete, judge, noise_key

REPORT_VERSION = 1
SCENARIO_QUESTION = {
    "S1b": "兩組玩家相隔多遠時分屬不同 region？",
    "S2": "守得住 TPS 的最大實體數是多少？",
    "S3": "鄰居要離多遠才不受影響，紅石與漏斗計數是否正確？",
    "S8": "強制合併與分割之後，物品、生物與紅石時序是否正確？",
}


def _failures(loaded: dict) -> dict:
    out = {}
    for arm in loaded["comparison"]["arms"]:
        runs = [r for r in loaded["runs"] if r["arm"] == arm["arm"]]
        out[arm["arm"]] = {
            "total": len(runs),
            "valid": sum(usable(r) for r in runs),
            "failed": [{"runId": r["id"], "reasons": r["reasons"]} for r in runs if r["status"] == "failed"],
            "invalid": [{"runId": r["id"], "reasons": r["reasons"]} for r in runs if r["status"] == "invalid"],
            "damaged": [r["id"] for r in runs
                        if r["status"] == "unreadable" or (r["status"] == "valid" and r.get("corrupt"))],
        }
    return out


def _arm_headline(arm: str, entries: list, failures: dict) -> dict:
    verdicts = Counter(e["verdict"] for e in entries if e["arm"] == arm)
    undecided = {"insufficient", "direction_only", "incomplete"}
    quiet = {"no_difference", "no_lag", "identical", "within_noise", "aa_ok"}
    tested = {"no_difference", "within_noise", "aa_ok"}
    if not failures[arm]["valid"]:
        tone, text = "bad", "沒有任何有效資料，不能下結論"
    elif verdicts["regressed"] and verdicts["improved"]:
        tone, text = "bad", "有改善也有退步"
    elif verdicts["regressed"]:
        tone, text = "bad", "有指標退步"
    elif verdicts["aa_bias"]:
        tone, text = "bad", "A/A 出現顯著差異：先檢查環境與流程"
    elif verdicts["improved"]:
        tone, text = "good", "有指標改善"
    elif verdicts["better_unconfirmed"]:
        tone, text = "warn", "數字較好，但還不能宣稱改善"
    elif not verdicts or (undecided & set(verdicts) and not tested & set(verdicts)):
        tone, text = "warn", "不能下結論"
    elif set(verdicts) <= quiet:
        tone, text = "neutral", "沒有測到差異"
    else:
        tone, text = "warn", "部分指標不能下結論，其餘沒有測到差異"
    failed = len(failures[arm]["failed"])
    if failed:
        tone = "bad"
        text = f"有 {failed} 次失敗的 run，不能宣稱改善" + (f"；{text}" if verdicts["regressed"] else "")
    return {"arm": arm, "tone": tone, "text": f"{arm}：{text}"}


def _warnings(loaded: dict, failures: dict) -> list:
    out = []
    for arm, info in failures.items():
        if info["failed"]:
            reasons = Counter(x for f in info["failed"] for x in f["reasons"])
            detail = "、".join(f"{k} ×{v}" for k, v in sorted(reasons.items())) or "原因不明"
            out.append({"tone": "bad", "text": f"{arm}：{len(info['failed'])} 次 run 失敗（{detail}）。"
                                               "失敗的 run 不列入配對差，該版本不能宣稱改善。"})
        if info["damaged"]:
            out.append({"tone": "bad", "text": f"{arm}：{len(info['damaged'])} 次 run 的資料缺漏或毀損"
                                               f"（{'、'.join(info['damaged'])}），沒有納入統計。"})
        others = [len(v["invalid"]) for k, v in failures.items() if k != arm]
        if len(info["invalid"]) >= 2 and others and not any(others):
            out.append({"tone": "bad", "text": f"只有 {arm} 反覆出現無效的 run（{len(info['invalid'])} 次），"
                                               "這本身可能是結果，需要查原因。"})
    invalid = sum(len(v["invalid"]) for v in failures.values())
    if invalid:
        out.append({"tone": "warn", "text": f"有 {invalid} 次無效的 run，沒有納入統計。"})
    if is_incomplete(loaded):
        out.append({"tone": "warn", "text": "比較尚未跑完（還有未執行或讀不到的 run）。"})
    return out


def _limitations(loaded: dict, noise_given: bool, s8_given: bool) -> list:
    comparison, runs = loaded["comparison"], loaded["runs"]
    sid = comparison["scenario"]["id"]
    out = [
        "結果只代表同一台機器、這組合成負載下的相對差異，TPS 絕對值不能推論到正式環境。",
        "負載由 bot 與固定布置的生物組成，走 loopback 網路，不含真實用戶端行為、延遲與掉包。",
        "一次伺服器啟動算一個樣本；信賴區間以「對」為單位重抽，對數少時區間仍可能過窄。",
    ]
    if comparison["scenario"]["params"].get("machineCalibrated") is False:
        out.append("machineEntityCount 還沒有校正（machineCalibrated 為 false），結果不能用來下正式結論。")
    if sid == "S1b":
        out.append("S1b 只回答切區距離，不能拿來宣稱 TPS 改善。")
    if sid == "S8":
        out.append("S8 通過只代表這次沒抓到錯誤，不代表沒有競態條件；它也不是完整的原版機制或外掛相容性測試。")
    if any(a["serverKind"] == "paper" for a in comparison["arms"]):
        out.append("Paper 整個伺服器視為一個 region：最差 region TPS 等於伺服器 TPS，意義和多 region 伺服器不同。")
    if sid != "S8" and comparison["level"] != "aa":
        if not noise_given:
            out.append("沒有提供 A/A 比較（--aa），無法判斷差異是否大於這台機器的雜訊。")
        if not s8_given:
            out.append("沒有提供 S8 結果（--s8），無法確認受測 jar 的正確性。")
    unsettled = sum(r["unsettled"] for r in runs if usable(r))
    if unsettled:
        out.append(f"有 {unsettled} 個 step 在安定條件未達成時量測。")
    informed = [r for r in runs if r["info"]]
    for label, getter in (
        ("JVM 參數", lambda i: [i["jvm"]["args"], i["jvm"]["version"], i["jvm"]["heapMaxMb"], i["jvm"]["gc"]]),
        ("硬體或核心分配", lambda i: i["hardware"]),
        ("測試工具版本", lambda i: [i["harness"], i["load"]["version"]]),
        ("tick 執行緒數", lambda i: i["server"]["tickThreads"]),
        ("伺服器設定", lambda i: i["server"]["configSha256"]),
    ):
        try:
            distinct = {dump(getter(r["info"])) for r in informed}
        except (KeyError, TypeError):
            continue
        if len(distinct) > 1:
            out.append(f"各 run 的{label}不完全相同，差異可能來自這裡而不是版本本身。")
    if any(r["info"]["server"].get("dirty") for r in informed):
        out.append("有受測版本是從含未提交修改的原始碼建置（dirty），結果無法由 commit 重現。")
    if sid in ("S3", "S8") and any(r["correctness"] is None and usable(r) for r in runs):
        out.append("有 run 缺少 correctness.json，正確性無法完整判定。")
    return out


def build_report(loaded: dict, aa: dict | None = None, s8: dict | None = None,
                 resamples: int = stats.BOOTSTRAP_RESAMPLES) -> dict:
    comparison = loaded["comparison"]
    scenario = comparison["scenario"]
    sid, level = scenario["id"], comparison["level"]
    noise, noise_notes = aa_noise(loaded, aa, resamples) if aa else ({}, [])
    gate = s8_gate(loaded, s8)
    failures = _failures(loaded)
    failed = Counter({arm: len(info["failed"]) for arm, info in failures.items()})

    primary = [k for k in comparison["primaryMetrics"] if k in METRICS]
    entries = family(loaded, primary, resamples)
    keys = {id(e): noise_key(comparison, e) for e in entries}
    judge(entries, level, is_incomplete(loaded), noise, gate, failed, keys)
    reference = family(loaded, [k for k in SCENARIO_METRICS[sid] if k not in primary], resamples)
    for entry in reference:
        entry["verdict"] = "reference"
        entry["verdictText"] = "未事先指定為主要指標，只供參考"

    baseline = comparison["arms"][0]["arm"]
    headlines = []
    if sid == "S8":
        for arm in comparison["arms"]:
            verdict = correctness_verdict([r for r in loaded["runs"] if r["arm"] == arm["arm"]])
            tone = {"pass": "good", "fail": "bad"}.get(verdict["verdict"], "warn")
            headlines.append({"arm": arm["arm"], "tone": tone, "text": f"{arm['arm']}：{verdict['text']}"})
    elif len(comparison["arms"]) == 1:
        headlines.append({"arm": baseline, "tone": "neutral", "text": "只有一個版本，不做比較；以下是量測值"})
    else:
        headlines = [_arm_headline(a["arm"], entries, failures) for a in comparison["arms"][1:]]

    if sid == "S3":
        for arm in comparison["arms"]:
            name = arm["arm"]
            if correctness_verdict([r for r in loaded["runs"] if r["arm"] == name])["verdict"] != "fail":
                continue
            headlines.insert(0, {"arm": name, "tone": "bad", "text": f"{name}：紅石或漏斗計數不正確"})
            for entry in entries:
                if entry["arm"] == name and entry["verdict"] == "improved":
                    entry["verdict"] = "better_unconfirmed"
                    entry["unmetConditions"] = ["本次比較的紅石或漏斗計數不正確"]
                    entry["verdictText"] = f"{name} 的數字較好，但計數不正確，不能宣稱改善"

    synthetic = any("SYNTHETIC" in str(r["info"]["hardware"].get("cpu", "")) for r in loaded["runs"] if r["info"])
    return {
        "reportVersion": REPORT_VERSION,
        "schemaVersion": comparison["schemaVersion"],
        "comparisonId": comparison["comparisonId"],
        "level": level,
        "synthetic": synthetic,
        "scenario": {"id": sid, "version": scenario["version"], "question": SCENARIO_QUESTION[sid]},
        "pairsPlanned": comparison["pairs"],
        "minPairs": MIN_PAIRS,
        "baseline": baseline,
        "arms": [
            {"arm": a["arm"], "label": a["label"], "serverKind": a["serverKind"], "commit": a["commit"],
             "jarSha256": a["jarSha256"], "s8": gate.get(a["arm"])}
            for a in comparison["arms"]
        ],
        "conclusion": {"headlines": headlines, "warnings": _warnings(loaded, failures)},
        "answers": answers(loaded),
        "tests": entries,
        "reference": reference,
        "secondary": secondary(loaded),
        "failures": failures,
        "runs": [
            {"runId": r["id"], "arm": r["arm"], "pair": r["pair"], "attempt": r["attempt"], "variant": r["variant"],
             "status": r["status"], "reasons": r["reasons"], "problems": r["problems"], "used": usable(r)}
            for r in loaded["runs"]
        ],
        "limitations": _limitations(loaded, aa is not None, s8 is not None) + noise_notes,
    }
