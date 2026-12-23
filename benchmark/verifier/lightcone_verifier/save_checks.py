"""把掃描結果和 manifest.json 比對，產生 correctness.json 的 items 與 entities。

契約的條件決定 pass 或 fail。另外還有幾項契約沒有要求的檢查，發現異常時把 pass 降為 inconclusive，
因為總數正確不代表物品與生物都在原來的地方。
"""

from __future__ import annotations

from collections import Counter, defaultdict

from .findings import FAIL, INCONCLUSIVE, Findings
from .items import FoundItem, path_text
from .world import Scan

NEAR_SITE_CHUNKS = 3  # 生物限制在 5×5 區塊內，多留一個區塊給圍牆邊緣
NEIGHBOURS = ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1))


def expected_from_scenario(params: dict) -> tuple[dict[str, int], int]:
    """依情境參數推算應有的物品總數與生物數。"""
    rigs, drop = params["rigs"], params["itemDrop"]
    shuttle = next(g["players"] for g in params["groups"] if g["name"] == "shuttle")
    items: Counter = Counter()
    items[rigs["hopperItem"]] += 2 * rigs["hoppersPerSite"] * rigs["hopperItemsPerRig"]
    items[drop["item"]] += shuttle * drop["stacksPerPlayer"] * drop["stackCount"]
    return dict(items), 2 * params["trackedMobs"]["perSite"]


def item_places(items: list[FoundItem]) -> dict[str, list[dict]]:
    """每種物品分布在哪裡，數量不符時用來找現場。"""
    out: dict[str, list[dict]] = defaultdict(list)
    for row in items:
        out[row.item].append({"count": row.count, "holder": row.holder, "path": path_text(row.path), **row.place})
    return dict(out)


def check_items(expected: dict[str, int], scan: Scan, findings: Findings) -> dict:
    totals = Counter()
    for row in scan.items:
        totals[row.item] += row.count
    by_item, failed = [], False
    for item, want in expected.items():
        have: int | None = totals[item]
        note = ""
        if not scan.readable:
            note = "，但存檔有讀不出來的部分，不能當成總數"
            if have > want:
                note = "，已經超過清單，剩下的部分還讀不出來，很可能是複製"
        elif item in scan.unknown_items and have <= want:
            note = "，但另外有無法判定的位置"
        if note:
            findings.add(INCONCLUSIVE, "items", "total_unknown", f"{item} 應有 {want} 個，已確認 {have} 個{note}", item=item, expected=want, actual=have)
            have = None
        elif have != want:
            failed = True
            word = f"多了 {have - want}" if have > want else f"少了 {want - have}"
            findings.add(FAIL, "items", "total_mismatch", f"{item} 應有 {want} 個，實際 {have} 個，{word} 個", item=item, expected=want, actual=have)
        by_item.append({"item": item, "expected": want, "actual": have})
    failed = failed or scan.readable and findings.any(FAIL, "items")
    unsure = not scan.readable or findings.any(INCONCLUSIVE, "items") or findings.any(INCONCLUSIVE, "save")
    return {"status": FAIL if failed else INCONCLUSIVE if unsure else "pass", "byItem": by_item}


def check_entities(expected: dict[str, dict], scan: Scan, findings: Findings) -> dict:
    """expected 是 UUID → {type, site}。"""
    found = defaultdict(list)
    for entity in scan.entities:
        found[entity.uuid].append(entity)

    duplicated = sorted(u for u, rows in found.items() if len(rows) > 1)
    for uuid in duplicated:
        rows = found[uuid]
        places = "；".join(_where(r.place) for r in rows)
        findings.add(FAIL, "entities", "duplicated_entity", f"{rows[0].type} {uuid} 出現 {len(rows)} 次：{places}", rows[1].place,
                     entity=uuid, expected=1, actual=len(rows))
    types = {e["type"] for e in expected.values()}
    unexpected = sorted(u for u, rows in found.items() if u not in expected and any(r.type in types for r in rows))
    for uuid in unexpected:
        findings.add(FAIL, "entities", "unexpected_entity", f"清單沒有的 {found[uuid][0].type} {uuid}", found[uuid][0].place, entity=uuid)
    for uuid in sorted(expected.keys() & found.keys()):
        if found[uuid][0].type != expected[uuid]["type"]:
            findings.add(INCONCLUSIVE, "entities", "type_changed", f"{uuid} 應為 {expected[uuid]['type']}，存檔裡是 {found[uuid][0].type}",
                         found[uuid][0].place, entity=uuid)

    missing: list[str] = []
    result = {"status": INCONCLUSIVE, "expected": len(expected), "found": None,
              "missing": missing, "duplicated": duplicated, "unexpected": unexpected}
    if not scan.readable:
        return result
    missing += sorted(expected.keys() - found.keys())
    for uuid in missing:
        findings.add(FAIL, "entities", "missing_entity", f"{expected[uuid]['site']} 的 {expected[uuid]['type']} {uuid} 不見了", entity=uuid, expected=1, actual=0)
    result["found"] = len(expected) - len(missing)
    if findings.any(FAIL, "entities"):
        result["status"] = FAIL
    elif not findings.any(INCONCLUSIVE, "entities") and not findings.any(INCONCLUSIVE, "save"):
        result["status"] = "pass"
    return result


def check_layout(params: dict, entities: dict[str, dict], scan: Scan, findings: Findings) -> None:
    """總數以外的檢查：每套漏斗裝置的物品數、物品與生物是否在該在的地方。"""
    rigs, hopper_item, drop_item = params["rigs"], params["rigs"]["hopperItem"], params["itemDrop"]["item"]
    start, distance, toward = params["offsetChunks"], params["separationChunks"], rigs["towardOtherChunks"]
    centers = {"siteA": start, "siteB": start + distance}
    rig_chunks = {"siteA": start + toward, "siteB": start + distance - toward}

    for site_uuid, info in entities.items():
        for entity in (e for e in scan.entities if e.uuid == site_uuid and "chunk" in e.place):
            x, z = entity.place["chunk"]
            if max(abs(x - centers[info["site"]]), abs(z)) > NEAR_SITE_CHUNKS:
                findings.add(INCONCLUSIVE, "entities", "wrong_site", f"{info['site']} 的 {entity.type} {site_uuid} 跑到圍牆外", entity.place, entity=site_uuid)

    if hopper_item == drop_item or not scan.readable:
        return
    held: dict[tuple, int] = Counter()
    per_site: Counter = Counter()
    site_of = {(x, 0): site for site, x in rig_chunks.items()}
    for row in scan.items:
        block = "path" not in row.place and row.path[0] == "block_entities"
        site = site_of.get(tuple(row.place.get("chunk", ())))
        if row.item == hopper_item:
            if block and site:
                per_site[site] += row.count
                held[row.place["world"], *row.place["pos"]] += row.count
            else:
                findings.add(INCONCLUSIVE, "items", "wrong_place", f"漏斗裝置的 {row.item} × {row.count} 出現在 {row.holder}", row.place, item=row.item, path=path_text(row.path))
        elif row.item == drop_item and row.holder not in ("player", "item"):
            findings.add(INCONCLUSIVE, "items", "wrong_place", f"玩家丟撿的 {row.item} × {row.count} 出現在 {row.holder}", row.place, item=row.item, path=path_text(row.path))

    each = rigs["hopperItemsPerRig"]
    for site, x in rig_chunks.items():
        want = rigs["hoppersPerSite"] * each
        if per_site[site] != want:
            findings.add(INCONCLUSIVE, "items", "site_total", f"{site} 的漏斗裝置應有 {want} 個 {hopper_item}，實際 {per_site[site]} 個",
                         {"chunk": [x, 0]}, item=hopper_item, expected=want, actual=per_site[site])
    for group in _connected({k: v for k, v in scan.blocks.items() if (k[1] >> 4, k[3] >> 4) in site_of}):
        total = sum(held[pos] for pos in group)
        if total % each:
            world, *pos = min(group)
            detail = "、".join(f"{scan.blocks[p].removeprefix('minecraft:')} ({p[1]}, {p[2]}, {p[3]}) 有 {held[p]}" for p in sorted(group) if held[p])
            findings.add(INCONCLUSIVE, "items", "rig_total", f"相連的裝置共有 {total} 個 {hopper_item}，不是每套 {each} 個的倍數：{detail}",
                         {"world": world, "chunk": [pos[0] >> 4, pos[2] >> 4], "pos": pos}, item=hopper_item, actual=total)


def _connected(blocks: dict[tuple, str]) -> list[set[tuple]]:
    left, groups = set(blocks), []
    while left:
        group, queue = set(), [left.pop()]
        while queue:
            world, x, y, z = here = queue.pop()
            group.add(here)
            for dx, dy, dz in NEIGHBOURS:
                near = (world, x + dx, y + dy, z + dz)
                if near in left:
                    left.remove(near)
                    queue.append(near)
        groups.append(group)
    return sorted(groups, key=min)


def _where(place: dict) -> str:
    if "player" in place:
        return f"玩家 {place['player']}"
    return f"{place['world']} 的 {place['file'].split('/')[-2]} 區塊 ({place['chunk'][0]}, {place['chunk'][1]})"
