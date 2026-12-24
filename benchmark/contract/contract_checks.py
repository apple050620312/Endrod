"""契約檢查：載入 schema，並檢查 JSON Schema 表達不了的跨欄位規則。"""

from __future__ import annotations

import json
import re
from datetime import datetime
from pathlib import Path

from jsonschema import Draft202012Validator
from referencing import Registry, Resource

ROOT = Path(__file__).resolve().parent
SCHEMA_DIR = ROOT / "schemas"


def load_json(path: Path):
    def reject(token):
        raise ValueError(f"JSON 不允許 {token}")

    return json.loads(Path(path).read_text(encoding="utf-8"), parse_constant=reject)


def load_ndjson(path: Path) -> list:
    raw = Path(path).read_bytes()
    if raw.startswith(b"\xef\xbb\xbf"):
        raise ValueError(f"{path}: 不可以有 BOM")
    if raw and not raw.endswith(b"\n"):
        raise ValueError(f"{path}: 最後一行沒有換行，可能被截斷")
    return [json.loads(line) for line in raw.decode("utf-8").splitlines()]


SCHEMAS = {p.name.removesuffix(".schema.json"): load_json(p) for p in sorted(SCHEMA_DIR.glob("*.schema.json"))}
REGISTRY = Registry().with_resources((doc["$id"], Resource.from_contents(doc)) for doc in SCHEMAS.values())
_VALIDATORS = {name: Draft202012Validator(doc, registry=REGISTRY) for name, doc in SCHEMAS.items()}


def schema_errors(name: str, instance) -> list:
    return list(_VALIDATORS[name].iter_errors(instance))


def leaf_errors(errors) -> list[tuple[str, str]]:
    """展開巢狀錯誤，回傳 (JSON Pointer, 失敗的關鍵字)。"""
    out = []
    for error in errors:
        if error.context:
            out.extend(leaf_errors(error.context))
        else:
            out.append(("/" + "/".join(str(p) for p in error.absolute_path), error.validator))
    return out


# ---------------------------------------------------------------- 情境


def resolve_params(scenario: dict, variant_index: int) -> dict:
    return {**scenario["params"], **scenario["variants"][variant_index]}


def scenario_rules(sc: dict) -> list[str]:
    errors = []
    unknown = {k for v in sc["variants"] for k in v} - set(sc["params"])
    if unknown:
        return [f"C01 variants 有 params 沒有的欄位：{sorted(unknown)}"]
    for index in range(len(sc["variants"])):
        params = resolve_params(sc, index)
        probe = {**sc, "params": params, "variants": [{}]}
        if schema_errors("scenario", probe):
            errors.append(f"C01 variants[{index}] 套用後不符合 schema")
            continue
        errors += _param_rules(sc["id"], params)
    for name in ("warmup", "settle"):
        t = sc["timing"][name]
        if not 3 * t["windowSeconds"] <= t["minSeconds"] <= t["maxSeconds"]:
            errors.append(f"C02 timing.{name} 必須符合 3 × windowSeconds ≤ minSeconds ≤ maxSeconds")
    steps = sc["steps"]
    if sc["id"] == "S1b":
        for prev, cur in zip(steps, steps[1:]):
            a, b = prev["separationChunks"], cur["separationChunks"]
            if (prev["direction"], cur["direction"]) == ("retreat", "approach"):
                errors.append("C03 approach 必須全部排在 retreat 之前")
            elif (cur["direction"] == "approach" and b >= a) or (cur["direction"] == "retreat" and b <= a):
                errors.append(f"C03 {cur['direction']} 的距離順序錯誤：{a} → {b}")
    elif sc["id"] == "S2":
        counts = [s["entityCount"] for s in steps]
        if counts != sorted(set(counts)):
            errors.append("C04 S2 的 entityCount 必須嚴格遞增")
    elif sc["id"] == "S3":
        distances = [s["separationChunks"] for s in steps]
        if len(distances) != len(set(distances)):
            errors.append("C04 S3 的 separationChunks 不可重複")
    return errors


def _param_rules(sid: str, p: dict) -> list[str]:
    errors = []
    sd = p["distance"]["simulationDistance"]
    for mix in filter(None, (p.get("entityMix"), p.get("mobLoad", {}).get("entityMix"))):
        if sum(e["weightPct"] for e in mix) != 100:
            errors.append("C05 entityMix 的 weightPct 加總必須是 100")
        if len({e["type"] for e in mix}) != len(mix):
            errors.append("C05 entityMix 的 type 不可重複")
    if "mobLoad" in p and (p["mobLoad"]["spreadChunks"] - 1) // 2 > sd:
        errors.append("C06 spreadChunks 超出模擬距離")
    if "rigs" in p and p["rigs"]["towardOtherChunks"] > sd - 1:
        errors.append("C06 rigs.towardOtherChunks 必須 ≤ 模擬距離 − 1")
    if sid == "S8":
        offsets = p["churn"]["bridgeOffsetsChunks"]
        if len(offsets) != p["groups"][2]["players"]:
            errors.append("C07 bridgeOffsetsChunks 的數量必須等於 shuttle 人數")
        if max(offsets) >= p["separationChunks"]:
            errors.append("C07 bridgeOffsetsChunks 必須小於 separationChunks")
        if p["rigs"]["hopperItem"] == p["itemDrop"]["item"]:
            errors.append("C07 hopperItem 與 itemDrop.item 必須不同")
    return errors


# ---------------------------------------------------------------- run.json 與 comparison.json


def run_rules(run: dict) -> list[str]:
    errors = []
    started = datetime.fromisoformat(run["startedAtUtc"].replace("Z", "+00:00"))
    delta = started - datetime.fromisoformat("1970-01-01T00:00:00+00:00")
    if (delta.days * 86400 + delta.seconds) * 1000 + delta.microseconds // 1000 != run["timing"]["t0UnixMs"]:
        errors.append("C10 startedAtUtc 與 timing.t0UnixMs 不是同一個時間")
    if run["runId"].split("_")[1] != run["arm"]:
        errors.append("C11 runId 裡的 arm 與 arm 欄位不同")
    params, load, server = run["scenario"]["params"], run["load"], run["server"]
    first, expected = 0, []
    for g in params["groups"]:
        expected.append({"name": g["name"], "firstBot": first, "count": g["players"]})
        first += g["players"]
    if load["groups"] != expected or load["bots"] != first:
        errors.append("C12 load.groups／bots 與 scenario.params.groups 不一致")
    for key in ("viewDistance", "simulationDistance"):
        if server[key] != params["distance"][key]:
            errors.append(f"C13 server.{key} 與 scenario.params.distance 不一致")
    window = run["timing"]["measureSeconds"] * 1000
    for index, step in enumerate(run["steps"]):
        if step["step"] != index:
            errors.append("C14 steps[].step 必須從 0 連續遞增")
        if step["status"] == "measured" and step["measureEndT"] - step["measureStartT"] != window:
            errors.append(f"C14 step {index} 的量測時段長度不等於 measureSeconds")
    if run["validity"]["status"] == "valid":
        if any(s["status"] != "measured" for s in run["steps"]):
            errors.append("C15 valid 的 run 不可以有沒量完的 step")
        if any(c["pass"] is False for c in run["validity"]["checks"].values()):
            errors.append("C15 valid 的 run 不可以有未通過的環境檢查")
        if any(c["pass"] is False for s in run["steps"] for c in s["precheck"] + s["postcheck"]):
            errors.append("C15 valid 的 run 不可以有未通過的前提或量測後檢查")
    return errors


def comparison_rules(cmp: dict) -> list[str]:
    errors = [*scenario_rules(cmp["scenario"])]
    arms = [a["arm"] for a in cmp["arms"]]
    if len(set(arms)) != len(arms):
        errors.append("C20 arm 代號重複")
    if sorted(cmp["stepOrder"]) != list(range(len(cmp["scenario"]["steps"]))):
        errors.append("C21 stepOrder 必須是 scenario.steps 索引的排列")
    elif cmp["scenario"]["stepOrder"] == "listed" and cmp["stepOrder"] != sorted(cmp["stepOrder"]):
        errors.append("C21 scenario.stepOrder 是 listed 時不可改變順序")
    if cmp["level"] == "aa" and len({(a["jarSha256"], a["configSha256"]) for a in cmp["arms"]}) != 1:
        errors.append("C22 aa 的每個 arm 必須是同一個 jar 與設定")
    if cmp["pairs"] % len(cmp["scenario"]["variants"]):
        errors.append("C23 pairs 必須是 variants 數量的倍數")
    if cmp["level"] == "full" and cmp["scenario"]["params"].get("machineCalibrated") is False:
        errors.append("C24 machineCalibrated 為 false 時不可執行 full")
    ids = [r["runId"] for r in cmp["runs"]]
    if len(set(ids)) != len(ids):
        errors.append("C25 runId 重複")
    blocks: dict = {}
    for r in cmp["runs"]:
        blocks.setdefault((r["pairIndex"], r["attempt"]), []).append(r)
        if r["runId"].split("_")[1] != r["arm"]:
            errors.append(f"C25 {r['runId']} 的 arm 不一致")
        if r["variantIndex"] != r["pairIndex"] % len(cmp["scenario"]["variants"]):
            errors.append(f"C23 {r['runId']} 的 variantIndex 錯誤")
    if {pair for pair, _ in blocks} != set(range(cmp["pairs"])):
        errors.append("C26 runs 沒有涵蓋每一對")
    for (pair, attempt), runs in blocks.items():
        order = [r["arm"] for r in sorted(runs, key=lambda r: r["orderInPair"])]
        if sorted(order) != sorted(arms) or sorted(r["orderInPair"] for r in runs) != list(range(len(arms))):
            errors.append(f"C26 第 {pair} 對第 {attempt} 次沒有剛好包含每個 arm 各一次")
        elif cmp["ordering"] == "abba" and order != (arms if pair % 2 == 0 else arms[::-1]):
            errors.append(f"C26 第 {pair} 對不符合 ABBA 順序")
    return errors


# ---------------------------------------------------------------- 控制協定


UNFINISHED = "：結束時"


def transcript_rules(lines: list[dict]) -> list[str]:
    """依 protocol/state-machine.json 逐行重播 control.ndjson。"""
    machine = load_json(ROOT / "protocol" / "state-machine.json")["components"]
    live = {n: {"state": c["initial"], "seq": 0, "pending": []} for n, c in machine.items()}
    errors, last_t = [], 0
    for number, line in enumerate(lines, 1):
        spec, cur, msg = machine[line["ch"]], live[line["ch"]], line["msg"]

        def allowed(states):
            wildcard = "*" in states and cur["state"] not in ("BOOT", *spec["ended"])
            return cur["state"] in states or wildcard

        def fail(text):
            errors.append(f"第 {number} 行（{line['ch']}，狀態 {cur['state']}）：{text}")

        if line["t"] < last_t:
            fail("t 倒退")
        last_t = line["t"]
        if line["dir"] == "cmd":
            c = spec["commands"][msg["cmd"]]
            if msg["seq"] != cur["seq"] + 1:
                fail(f"seq 應為 {cur['seq'] + 1}")
            cur["seq"] = msg["seq"]
            if cur["pending"] and not c.get("preempts"):
                fail(f"前一個指令尚未結束就送出 {msg['cmd']}")
            elif not allowed(c["from"]):
                fail(f"不可送出 {msg['cmd']}")
            cur["pending"].append((msg["seq"], c, cur["state"]))
            cur["state"] = c["during"]
            continue
        event = msg["event"]
        if event in spec["unsolicited"]:
            u = spec["unsolicited"][event]
            if not allowed(u["from"]):
                fail(f"不應出現 {event}")
            cur["state"] = u["to"] or cur["state"]
            continue
        entry = next((p for p in cur["pending"] if p[0] == msg["seq"]), None)
        if entry is None:
            fail(f"{event} 的 seq {msg['seq']} 沒有對應的指令")
            continue
        _, c, before = entry
        newest = entry is cur["pending"][-1]
        if event == "error":
            cur["pending"].remove(entry)
            if newest:
                cur["state"] = before if msg["recoverable"] else "FAILED"
        elif event == spec.get("progress", {}).get("event"):
            if cur["state"] not in spec["progress"]["during"]:
                fail("不應出現 progress")
        elif not newest:
            fail(f"被中止的指令只能以 error 結束，收到 {event}")
        elif event == c.get("ack", {}).get("event") and cur["state"] == c["during"]:
            cur["state"] = c["ack"]["to"]
        elif event == c["success"] and ("ack" not in c or cur["state"] == c["ack"]["to"]):
            if len(cur["pending"]) > 1:
                fail(f"{event} 之前，被中止的指令必須先以 error 結束")
            cur["pending"].clear()
            cur["state"] = c["to"]
        else:
            fail(f"不應出現 {event}")
    for name, cur in live.items():
        if cur["pending"]:
            errors.append(f"{name}{UNFINISHED}仍有指令沒有回覆")
        elif cur["state"] not in (*machine[name]["ended"], "FAILED"):
            errors.append(f"{name}{UNFINISHED}停在 {cur['state']}")
    return errors


# ---------------------------------------------------------------- 整個 run 目錄

NDJSON = {"players": "players-line", "regions": "regions-line", "loadgen": "loadgen-line", "os": "os-line", "rigs": "rigs-line", "control": "control-line"}


def _in_window(line: dict, steps: dict) -> str | None:
    step = steps.get(line["step"])
    if step is None or step["measureStartT"] is None:
        return "step 不存在或沒有量測"
    return None


def mspt_fields_error(row: dict) -> str | None:
    """regions.ndjson 的統計欄位必須由同一行的 msptSamples 算出。"""
    ordered = sorted(row["msptSamples"] or [])
    want = dict.fromkeys(("msptP50", "msptP95", "msptMax", "util"))
    if ordered:
        want |= {f"msptP{p}": ordered[-(-p * len(ordered) // 100) - 1] for p in (50, 95)}
        want["msptMax"] = ordered[-1]
        if row["seconds"] > 0:
            want["util"] = min(1.0, sum(ordered) / (row["seconds"] * 1000))
    for key, value in want.items():
        if (row[key] is None) != (value is None) or (value is not None and abs(row[key] - value) > 1e-6):
            return f"{key} 是 {row[key]}，由 msptSamples 算出的是 {value}"
    return None


LOADGEN_DIED = re.compile(r"^\[\d+\] harness_error：loadgen 提早結束，結束代碼 -?\d+\r?$", re.MULTILINE)


def loadgen_died(run_dir: Path, run: dict) -> bool:
    """loadgen 自己先結束，而且 run 已經因此中止並標成 invalid。這時它的對話不可能收尾。"""
    validity, log = run["validity"], run_dir / "runner.log"
    return (
        validity["status"] == "invalid"
        and "harness_error" in validity["reasons"]
        and any(s["status"] != "measured" for s in run["steps"])
        and log.is_file()
        and LOADGEN_DIED.search(log.read_text(encoding="utf-8", errors="replace")) is not None
    )


def run_dir_errors(run_dir: Path) -> list[str]:
    run_dir = Path(run_dir)
    errors: list[str] = []
    docs: dict = {}

    def check(name, schema, instance, label):
        found = [f"{label}: {p} [{k}]" for p, k in leaf_errors(schema_errors(schema, instance))]
        errors.extend(found)
        return not found

    for name, schema in (("run", "run"), ("scenario", "scenario"), ("summary", "summary"), ("correctness", "correctness"), ("manifest", "manifest")):
        path = run_dir / f"{name}.json"
        if path.exists():
            doc = load_json(path)
            if check(name, schema, doc, path.name):
                docs[name] = doc
    if "run" not in docs or "scenario" not in docs:
        return errors + ["缺少合格的 run.json 或 scenario.json，停止檢查"]
    run, sid = docs["run"], docs["run"]["scenario"]["id"]
    errors += run_rules(run) + scenario_rules(docs["scenario"])
    if docs["scenario"]["params"] != run["scenario"]["params"]:
        errors.append("C30 scenario.json 的 params 與 run.json 不同")
    for name in ("summary", "correctness", "manifest"):
        if name in docs and docs[name]["runId"] != run["runId"]:
            errors.append(f"C30 {name}.json 的 runId 不同")
    required = ["players", "regions", "loadgen", "os", "control"] + (["rigs"] if sid in ("S3", "S8") else [])
    lines: dict = {}
    for name, schema in NDJSON.items():
        path = run_dir / f"{name}.ndjson"
        if not path.exists():
            if name in required and run["validity"]["status"] == "valid":
                errors.append(f"C31 缺少 {path.name}")
            continue
        try:
            rows = load_ndjson(path)
        except ValueError as exc:
            errors.append(str(exc))
            continue
        if all([check(name, schema, row, f"{path.name}:{i}") for i, row in enumerate(rows, 1)]):
            lines[name] = rows
    steps = {s["step"]: s for s in run["steps"]}
    buckets = run["timing"]["measureSeconds"] // run["timing"]["bucketSeconds"]
    seen_regions = {(r["step"], r["bucket"], r["regionId"]) for r in lines.get("regions", [])}
    for name, key in (("players", "player"), ("regions", "regionId"), ("loadgen", "player")):
        seen = set()
        for i, row in enumerate(lines.get(name, []), 1):
            if row.get("type", "rate") != "rate":
                continue
            where = f"{name}.ndjson:{i}"
            if problem := _in_window(row, steps):
                errors.append(f"C32 {where}: {problem}")
                continue
            if row["bucket"] >= buckets:
                errors.append(f"C32 {where}: bucket 超出範圍")
            ident = (row["step"], row["bucket"], row[key])
            if ident in seen:
                errors.append(f"C33 {where}: 重複的 {ident}")
            seen.add(ident)
            if name == "players" and "regions" in lines and (row["step"], row["bucket"], row["regionId"]) not in seen_regions:
                errors.append(f"C34 {where}: regions.ndjson 沒有對應的 region")
            if name == "regions" and row["msptSamples"] is not None and len(row["msptSamples"]) > row["ticks"] + 1:
                errors.append(f"C35 {where}: msptSamples 比 ticks 多")
            if name == "regions" and (problem := mspt_fields_error(row)):
                errors.append(f"C36 {where}: {problem}")
            if name == "regions" and row["regionId"] != "server" and int(re.match(r"w(\d+)", row["regionId"])[1]) >= len(run["server"]["worlds"]):
                errors.append(f"C35 {where}: 世界編號超出 server.worlds")
    if "control" in lines:
        found = transcript_rules(lines["control"])
        unfinished = f"loadgen{UNFINISHED}"
        if any(e.startswith(unfinished) for e in found) and loadgen_died(run_dir, run):
            found = [e for e in found if not e.startswith(unfinished)]
        errors += [f"control.ndjson {e}" for e in found]
    return errors
