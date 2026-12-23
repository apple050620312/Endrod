"""計數裝置與合併次數的檢查，公式見契約 METRICS.md 第 4、6 節。"""

from __future__ import annotations

from collections import defaultdict
from statistics import median

from .findings import FAIL, INCONCLUSIVE, Findings

MIN_BUCKET_SECONDS = 2.5
SITES = {"S3": ("machine", "neighbor"), "S8": ("siteA", "siteB")}
KINDS = {"clock": ("clocksPerSite", "clockPeriodTicks"), "hopper": ("hoppersPerSite", "hopperPeriodTicks")}


def _groups(run: dict) -> dict[str, set[str]]:
    return {g["name"]: {f"b{i:04d}" for i in range(g["firstBot"], g["firstBot"] + g["count"])} for g in run["load"]["groups"]}


def check_rigs(kind: str, run: dict, rows: list[dict] | None, players: list[dict] | None, findings: Findings) -> dict:
    """回傳 correctness.json 的 clocks 或 hoppers。"""
    category = f"{kind}s"
    result = {"status": INCONCLUSIVE, "rigs": 0, "failedRigs": []}
    steps = [s["step"] for s in run["steps"] if s["status"] == "measured"]
    if rows is None or not steps:
        findings.add(INCONCLUSIVE, category, "no_data", "沒有可用的 rigs.ndjson" if rows is None else "沒有任何量測完成的 step")
        return result

    params, groups = run["scenario"]["params"]["rigs"], _groups(run)
    count_key, period_key = KINDS[kind]
    sites = SITES[run["scenario"]["id"]]
    expected = {(step, f"{kind}-{site}-{i:02d}") for step in steps for site in sites for i in range(params[count_key])}
    totals: dict[tuple[int, str], int] = defaultdict(int)
    for row in players or []:
        totals[row["step"], row["player"]] += row["ticks"]

    judged = True
    seen: set[tuple[int, str]] = set()
    failed: dict[tuple[int, str], str] = {}
    mine = [r for r in rows if r["kind"] == kind and r["step"] in steps]
    for row in mine:
        ident = (row["step"], row["rigId"])
        where = f"step {row['step']} 的 {row['rigId']}"
        problem = None
        if ident in seen:
            problem = "同一個 step 有兩行"
        elif row["rigId"].rsplit("-", 1)[0] != f"{kind}-{row['site']}":
            problem = f"rigId 和 kind、site（{row['site']}）不一致"
        elif row["periodTicks"] != params[period_key]:
            problem = f"periodTicks 是 {row['periodTicks']}，情境設定是 {params[period_key]}"
        seen.add(ident)
        members = [totals[row["step"], p] for p in groups[row["site"]] if (row["step"], p) in totals]
        if problem is None and not members:
            problem = "沒有這一組玩家的 tick 資料，無法判斷裝置是否停住"
        if problem:
            judged = False
            findings.add(INCONCLUSIVE, category, "bad_rig_data", f"{where}：{problem}")
        ticks, count, period = row["ticks"], row["count"], row["periodTicks"]
        if members and ticks < 0.9 * median(members):
            failed.setdefault(ident, "frozen")
            findings.add(FAIL, category, "frozen", f"{where} 只執行 {ticks} tick，同組玩家的中位數是 {median(members):g}",
                         expected=median(members), actual=ticks)
        elif abs(count * period - ticks) > period:
            failed.setdefault(ident, "count_mismatch")
            findings.add(FAIL, category, "count_mismatch", f"{where} 在 {ticks} tick 內應計數約 {ticks / period:.1f} 次，實際 {count} 次",
                         expected=round(ticks / period, 1), actual=count)
        elif ticks < period:
            judged = False
            findings.add(INCONCLUSIVE, category, "too_few_ticks", f"{where} 只執行 {ticks} tick，不到一個週期，計數 {count} 證明不了任何事")
    for ident in sorted(expected - seen):
        failed[ident] = "missing"
        findings.add(FAIL, category, "missing", f"step {ident[0]} 沒有 {ident[1]} 的資料")
    for ident in sorted(seen - expected):
        judged = False
        findings.add(INCONCLUSIVE, category, "bad_rig_data", f"step {ident[0]} 出現情境沒有的裝置 {ident[1]}")

    result["rigs"] = len(mine)
    result["failedRigs"] = [{"step": s, "rigId": r, "cause": cause} for (s, r), cause in sorted(failed.items())]
    result["status"] = FAIL if failed else "pass" if judged else INCONCLUSIVE
    return result


def check_churn(run: dict, players: list[dict] | None, findings: Findings) -> dict | None:
    if run["server"]["kind"] == "paper":
        return None
    limits = run["scenario"]["params"]["churn"]
    groups = _groups(run)
    first, second = (groups[g["name"]] for g in run["load"]["groups"][:2])
    merges = splits = 0
    for step in (s["step"] for s in run["steps"] if s["status"] == "measured"):
        regions: dict[int, tuple[set, set]] = defaultdict(lambda: (set(), set()))
        for row in players or []:
            if row["step"] == step and row["seconds"] >= MIN_BUCKET_SECONDS:
                for side, members in enumerate((first, second)):
                    if row["player"] in members:
                        regions[row["bucket"]][side].add(row["regionId"])
        states = [bool(a & b) for _, (a, b) in sorted(regions.items()) if a and b]
        merges += sum(now and not before for before, now in zip(states, states[1:]))
        splits += sum(before and not now for before, now in zip(states, states[1:]))
    enough = merges >= limits["minMerges"] and splits >= limits["minSplits"]
    if not enough:
        findings.add(INCONCLUSIVE, "churn", "not_enough_churn",
                     f"合併 {merges} 次、分割 {splits} 次，至少要 {limits['minMerges']}、{limits['minSplits']} 次才算測到")
    return {"status": "pass" if enough else INCONCLUSIVE, "merges": merges, "splits": splits,
            "minMerges": limits["minMerges"], "minSplits": limits["minSplits"]}
