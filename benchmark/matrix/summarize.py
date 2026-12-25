"""把一場的原始資料算成一組數字，再把多場合併成平均與 95% 信賴區間。只用標準函式庫。

TPS 與 MSPT 的定義和 benchmark/contract/METRICS.md 相同：
  tps      每 5 秒一格，取所有玩家 TPS 的平均（每位玩家最高算 20），再對所有格取平均
  tpsLow5  所有「玩家 × 格」的 TPS 由低到高排序，最低 5% 的平均
  mspt*    有玩家的區域，每個 tick 的耗時合在一起取百分位（nearest-rank）；Paper 只有一個區域
  cores    量測時段內，伺服器程序平均用掉幾個邏輯處理器
"""
import json, math, pathlib, statistics as st, sys

# 雙尾 95% 的 t 值，索引是自由度
T95 = [None, 12.706, 4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228, 2.201, 2.179, 2.160, 2.145, 2.131,
       2.120, 2.110, 2.101, 2.093, 2.086]
MIN_SECONDS = 2.5
FIELDS = ("tps", "tpsLow5", "msptP50", "msptP95", "msptMax", "cores", "liveHeapMb", "rssMb", "entities", "chunks", "regions")


def rank(values, p):
    return values[math.ceil(p / 100 * len(values)) - 1] if values else None


def tps(row):
    return min(20.0, row["ticks"] / row["seconds"])


def rows(path):
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines()] if path.is_file() else []


def step_numbers(players, regions, osrows, step, start, end):
    ps = [r for r in players if r["step"] == step and r["seconds"] >= MIN_SECONDS]
    rs = [r for r in regions if r["step"] == step]
    buckets = {}
    for r in ps:
        buckets.setdefault(r["bucket"], []).append(tps(r))
    every = sorted(t for v in buckets.values() for t in v)
    low = every[:max(1, math.ceil(len(every) * 0.05))]
    mspt = sorted(x for r in rs if r["players"] > 0 and r["seconds"] >= MIN_SECONDS for x in r["msptSamples"] or [])
    per = {}
    for r in rs:
        b = per.setdefault(r["bucket"], [0, 0, 0])
        b[0] += r["entities"]; b[1] += r["chunks"]; b[2] += r["players"] > 0
    window = [r for r in osrows if start <= r["t"] <= end]
    middle = lambda k: st.median(b[k] for b in per.values()) if per else None
    return {"tps": st.mean(st.mean(v) for v in buckets.values()) if buckets else None, "tpsLow5": st.mean(low) if low else None,
            "msptP50": rank(mspt, 50), "msptP95": rank(mspt, 95), "msptMax": mspt[-1] if mspt else None,
            "cores": st.mean(r["server"] for r in window) if window else None, "rssMb": max((r["rssMb"] for r in window), default=None),
            "entities": middle(0), "chunks": middle(1), "regions": middle(2), "players": len({r["player"] for r in ps}),
            "otherMedian": st.median(r["other"] for r in window) if window else None,
            "otherP95": rank(sorted(r["other"] for r in window), 95), "steal": st.mean(r["steal"] for r in window) if window else None,
            "loadgenCores": st.mean(r["loadgen"] for r in window) if window else None,
            "throttledMs": window[-1].get("throttledMs", 0) - window[0].get("throttledMs", 0) if window else None}


def groups_of(scenario):
    """契約情境的分組：名稱對應玩家名稱的集合。"""
    first, out = 0, {}
    for g in scenario.get("params", {}).get("groups", []):
        out[g["name"]] = {f"b{i:04d}" for i in range(first, first + g["players"])}
        first += g["players"]
    return out


def group_tps(players, names, step):
    buckets = {}
    for r in players:
        if r["step"] == step and r["seconds"] >= MIN_SECONDS and r["player"] in names:
            buckets.setdefault(r["bucket"], []).append(tps(r))
    return st.mean(st.mean(v) for v in buckets.values()) if buckets else None


def group_mspt(players, regions, names, step):
    """契約 METRICS.md 第 4 節：每格找出這組玩家所在的區域，把那些區域的 tick 耗時合在一起。同一格的同一個區域只算一次。"""
    where = {(r["bucket"], r["regionId"]) for r in players
             if r["step"] == step and r["seconds"] >= MIN_SECONDS and r["player"] in names}
    mspt = sorted(x for r in regions if r["step"] == step and r["seconds"] >= MIN_SECONDS
                  and (r["bucket"], r["regionId"]) in where for x in r["msptSamples"] or [])
    return {"msptP50": rank(mspt, 50), "msptP95": rank(mspt, 95), "msptMax": mspt[-1] if mspt else None}


def rigs_check(run, scenario, players):
    """用現有的檢查程式判斷每個紅石時鐘與漏斗的次數對不對。沒有裝置的情境回傳 None。"""
    data = rows(run / "rigs.ndjson")
    if "rigs" not in scenario.get("params", {}):
        return None
    sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1] / "verifier"))
    from lightcone_verifier.findings import Findings
    from lightcone_verifier.rigs import check_rigs
    first, listed = 0, []
    for g in scenario["params"]["groups"]:
        listed.append({"name": g["name"], "firstBot": first, "count": g["players"]})
        first += g["players"]
    fake = {"steps": [{"step": i, "status": "measured"} for i in range(len(scenario["steps"]))], "scenario": scenario, "load": {"groups": listed}}
    checks = {kind: check_rigs(kind, fake, data or None, players, Findings()) for kind in ("clock", "hopper")}
    return {k: {"status": v["status"], "rigs": v["rigs"], "failed": len(v["failedRigs"])} for k, v in checks.items()}


def summarize(run):
    """一場的每個 step 一組數字，加上有沒有問題。"""
    run = pathlib.Path(run)
    result = json.loads((run / "result.json").read_text(encoding="utf-8"))
    players, regions, osrows = (rows(run / f"{n}.ndjson") for n in ("players", "regions", "os"))
    scenario = json.loads((run / "scenario.json").read_text(encoding="utf-8")) if (run / "scenario.json").is_file() else {}
    result["rigs"] = rigs_check(run, scenario, players) if result.get("steps") else None
    names, out = groups_of(scenario), []
    for s in result.get("steps", []):
        n = step_numbers(players, regions, osrows, s["step"], s["startT"], s["endT"])
        out.append({**n, "liveHeapMb": result.get("liveHeapMb"), "settled": s["settled"], "params": s.get("params"),
                    "minMovesPerSec": s["minMovesPerSec"], "step": s["step"], "groups": {k: {"tps": group_tps(players, v, s["step"]), **group_mspt(players, regions, v, s["step"])}
                               for k, v in names.items()}})
        if names:
            # 第一組是負載所在的地方。合在一起算時，沒有負載的對照區域會把百分位拉低
            out[-1].update({k: v for k, v in out[-1]["groups"][next(iter(names))].items() if k != "tps"})
    return result, out


def interval(values):
    """平均與 95% 信賴區間的半寬（t 分布）。少於兩個值時半寬是 None。"""
    values = [v for v in values if v is not None]
    if not values:
        return None, None
    if len(values) == 1:
        return values[0], None
    return st.mean(values), T95[min(len(values) - 1, len(T95) - 1)] * st.stdev(values) / math.sqrt(len(values))


def paired(a, b):
    """同一輪的 b − a，回傳平均差與 95% 信賴區間的半寬。"""
    return interval([y - x for x, y in zip(a, b) if x is not None and y is not None])


def paired_ratio(a, b):
    """同一輪的 b ÷ a，取對數後計算。回傳（比值, 下限, 上限）。"""
    logs = [math.log(y / x) for x, y in zip(a, b) if x and y]
    mean, half = interval(logs)
    if mean is None:
        return None, None, None
    return math.exp(mean), *((None, None) if half is None else (math.exp(mean - half), math.exp(mean + half)))


def judge(low, high, neutral, higher_is_better):
    """區間不含中立值才說快或慢。"""
    if low is None:
        return "只有一輪，不能判斷"
    if low <= neutral <= high:
        return "看不出差別"
    return "較好" if (low > neutral) == higher_is_better else "較差"


if __name__ == "__main__":
    for path in sys.argv[1:]:
        result, steps = summarize(path)
        print(pathlib.Path(path).name, "通過" if result["ok"] and not result["reasons"] else result["reasons"], result.get("rigs") or "")
        for s in steps:
            print("  ", json.dumps({k: round(v, 2) if isinstance(v, float) else v for k, v in s.items()}, ensure_ascii=False))
