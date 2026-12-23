"""情境檔的跨欄位規則 C01～C07，JSON Schema 表達不了的部分。

各元件不呼叫彼此的程式碼，所以這裡照契約自己實作；測試會拿契約的檢查程式比對，兩邊的結論必須相同。
"""

from __future__ import annotations

from . import contract


def errors(scenario: dict) -> list[str]:
    """scenario 必須已經符合 schema。"""
    params, variants, steps = scenario["params"], scenario["variants"], scenario["steps"]
    unknown = {key for variant in variants for key in variant} - set(params)
    if unknown:
        return [f"C01 variants 有 params 沒有的欄位：{sorted(unknown)}"]
    found = []
    for index, variant in enumerate(variants):
        resolved = {**params, **variant}
        if contract.schema_errors("scenario", {**scenario, "params": resolved, "variants": [{}]}):
            found.append(f"C01 variants[{index}] 套用後不符合 schema")
        else:
            found += _params(scenario["id"], resolved)
    for name in ("warmup", "settle"):
        timing = scenario["timing"][name]
        if not 3 * timing["windowSeconds"] <= timing["minSeconds"] <= timing["maxSeconds"]:
            found.append(f"C02 timing.{name} 必須符合 3 × windowSeconds ≤ minSeconds ≤ maxSeconds")
    return found + _steps(scenario["id"], steps)


def _params(sid: str, params: dict) -> list[str]:
    found = []
    simulation = params["distance"]["simulationDistance"]
    load, rigs = params.get("mobLoad"), params.get("rigs")
    for mix in (params.get("entityMix"), (load or {}).get("entityMix")):
        if not mix:
            continue
        if sum(entry["weightPct"] for entry in mix) != 100:
            found.append("C05 entityMix 的 weightPct 加總必須是 100")
        if len({entry["type"] for entry in mix}) != len(mix):
            found.append("C05 entityMix 的 type 不可重複")
    if load and (load["spreadChunks"] - 1) // 2 > simulation:
        found.append("C06 spreadChunks 超出模擬距離")
    if rigs and rigs["towardOtherChunks"] > simulation - 1:
        found.append("C06 rigs.towardOtherChunks 必須 ≤ 模擬距離 − 1")
    if sid == "S8":
        offsets = params["churn"]["bridgeOffsetsChunks"]
        if len(offsets) != params["groups"][2]["players"]:
            found.append("C07 bridgeOffsetsChunks 的數量必須等於 shuttle 人數")
        if max(offsets) >= params["separationChunks"]:
            found.append("C07 bridgeOffsetsChunks 必須小於 separationChunks")
        if rigs["hopperItem"] == params["itemDrop"]["item"]:
            found.append("C07 hopperItem 與 itemDrop.item 必須不同")
    return found


def _steps(sid: str, steps: list[dict]) -> list[str]:
    found = []
    if sid == "S1b":
        for before, after in zip(steps, steps[1:]):
            a, b, direction = before["separationChunks"], after["separationChunks"], after["direction"]
            if (before["direction"], direction) == ("retreat", "approach"):
                found.append("C03 approach 必須全部排在 retreat 之前")
            elif (b >= a) if direction == "approach" else (b <= a):
                found.append(f"C03 {direction} 的距離順序錯誤：{a} → {b}")
    elif sid == "S2":
        counts = [step["entityCount"] for step in steps]
        if counts != sorted(set(counts)):
            found.append("C04 S2 的 entityCount 必須嚴格遞增")
    elif sid == "S3":
        distances = [step["separationChunks"] for step in steps]
        if len(distances) != len(set(distances)):
            found.append("C04 S3 的 separationChunks 不可重複")
    return found
