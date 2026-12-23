"""在 NBT 裡找出追蹤物品。

做法分兩步：先沿著已知的物品欄位計數，再把整份資料裡所有出現物品 ID 的地方列出來比對。
有任何一處不在已知欄位內，就回報「無法判定」，不會默默漏掉。

欄位名稱與格數依據 Minecraft 26.3（DataVersion 5023）。
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

SLOT_BLOCKS = {
    "chest": 27, "trapped_chest": 27, "barrel": 27, "shulker_box": 27,
    "hopper": 5, "dispenser": 9, "dropper": 9, "crafter": 9,
    "furnace": 3, "blast_furnace": 3, "smoker": 3, "brewing_stand": 5,
    "campfire": 4, "chiseled_bookshelf": 6, "shelf": 3,
}
SINGLE_BLOCKS = {"jukebox": "RecordItem", "lectern": "Book", "decorated_pot": "item", "brushable_block": "item"}
SLOT_ENTITIES = {
    "chest_minecart": 27, "hopper_minecart": 5, "donkey": 15, "mule": 15, "llama": 15, "trader_llama": 15,
}
LIST_ENTITIES = {"villager", "wandering_trader", "piglin", "pillager", "allay"}
SINGLE_ENTITIES = {
    "item": "Item", "item_frame": "Item", "glow_item_frame": "Item", "item_display": "item",
    "arrow": "item", "spectral_arrow": "item", "trident": "item",
}
PLAYER_SLOTS = {"Inventory": 36, "EnderItems": 27}
MAX_STACK = 99

Path_ = tuple


@dataclass
class FoundItem:
    item: str
    count: int
    place: dict
    path: Path_
    holder: str


@dataclass
class ItemSearch:
    """一份 NBT（一個區塊或一位玩家）的搜尋結果。"""

    pattern: re.Pattern
    tracked: frozenset[str]
    found: list[FoundItem] = field(default_factory=list)
    lost: list[tuple[FoundItem, str]] = field(default_factory=list)
    explained: set[Path_] = field(default_factory=set)
    ignored: list[Path_] = field(default_factory=list)

    def stack(self, node, path: Path_, place: dict, holder: str, times: int = 1, lost: str | None = None) -> None:
        if isinstance(node, str):  # 樣板形式的物品可以只寫 ID
            node, id_path = {"id": node}, path
        elif isinstance(node, dict):
            id_path = path + ("id",)
        else:
            return
        item, count = node.get("id"), node.get("count", 1)
        if not isinstance(count, int):
            return  # 不記為已解釋，之後會列為無法判定
        if not 1 <= count <= MAX_STACK:
            lost = lost or f"數量 {count} 超出 1～{MAX_STACK}"
        if item in self.tracked:
            row = FoundItem(item, count * times, place, path, holder)
            self.found.append(row)
            self.explained.add(id_path)
            if lost:
                self.lost.append((row, lost))
        components = node.get("components")
        if not isinstance(components, dict):
            return
        times *= max(count, 0)
        base = path + ("components",)
        for name in ("minecraft:bundle_contents", "minecraft:charged_projectiles"):
            for i, inner in enumerate(_list(components.get(name))):
                self.stack(inner, base + (name, i), place, holder, times, lost)
        name = "minecraft:container"
        used: set[int] = set()
        for i, entry in enumerate(_list(components.get(name))):
            if isinstance(entry, dict):
                slot = entry.get("slot")
                why = lost or (f"格子編號 {slot} 重複" if slot in used else None)
                used.add(slot)
                self.stack(entry.get("item"), base + (name, i, "item"), place, holder, times, why)
        name = "minecraft:sulfur_cube_content"
        self.stack(components.get(name), base + (name,), place, holder, times, lost)
        self.ignored.append(base + ("minecraft:use_remainder",))

    def slots(self, node, size: int, path: Path_, place: dict, holder: str) -> None:
        used: set[int] = set()
        for i, entry in enumerate(_list(node)):
            if not isinstance(entry, dict):
                continue
            slot = entry.get("Slot", 0)
            slot = slot & 0xFF if isinstance(slot, int) else -1
            why = f"格子編號 {slot} 超出 {size} 格" if not 0 <= slot < size else f"格子編號 {slot} 重複" if slot in used else None
            used.add(slot)
            self.stack(entry, path + (i,), place, holder, lost=why)

    def equipment(self, node: dict, path: Path_, place: dict, holder: str) -> None:
        worn = node.get("equipment")
        for slot, item in (worn if isinstance(worn, dict) else {}).items():
            self.stack(item, path + ("equipment", slot), place, holder)

    def block_entity(self, node: dict, path: Path_, place: dict) -> None:
        kind = _short(node.get("id"))
        if kind in SLOT_BLOCKS:
            self.slots(node.get("Items"), SLOT_BLOCKS[kind], path + ("Items",), place, kind)
        elif kind in SINGLE_BLOCKS:
            name = SINGLE_BLOCKS[kind]
            self.stack(node.get(name), path + (name,), place, kind)
        # 熔爐記錄的是配方名稱，可能剛好和物品同名。
        self.ignored.append(path + ("RecipesUsed",))

    def entity(self, node: dict, path: Path_, place: dict) -> None:
        kind = _short(node.get("id"))
        size = 27 if kind.endswith(("_chest_boat", "_chest_raft")) else SLOT_ENTITIES.get(kind)
        if size:
            self.slots(node.get("Items"), size, path + ("Items",), place, kind)
        if kind in LIST_ENTITIES:
            for i, item in enumerate(_list(node.get("Inventory"))):
                self.stack(item, path + ("Inventory", i), place, kind)
        if kind in SINGLE_ENTITIES:
            name = SINGLE_ENTITIES[kind]
            self.stack(node.get(name), path + (name,), place, kind)
        self.equipment(node, path, place, kind)
        # 交易內容是價目表，不是真的物品。
        self.ignored.append(path + ("Offers",))

    def player(self, node: dict, place: dict) -> None:
        for name, size in PLAYER_SLOTS.items():
            self.slots(node.get(name), size, (name,), place, "player")
        self.equipment(node, (), place, "player")
        self.ignored.append(("recipeBook",))

    def unexplained(self, root: dict) -> tuple[list[Path_], int]:
        """回傳（不在已知欄位內的位置, 全部出現次數）。"""
        ignored = set(self.ignored)
        unknown, total = [], 0
        for path in _occurrences(root, (), self.pattern):
            total += 1
            if path not in self.explained and not any(path[:n] in ignored for n in range(1, len(path) + 1)):
                unknown.append(path)
        return unknown, total


def make_pattern(items) -> re.Pattern:
    names = "|".join(sorted(re.escape(i.removeprefix("minecraft:")) for i in items))
    return re.compile(rf"minecraft:(?:{names})(?![a-z0-9_./-])")


def _short(kind) -> str:
    return kind.removeprefix("minecraft:") if isinstance(kind, str) else ""


def _list(node) -> list:
    return node if isinstance(node, list) else []


def _occurrences(node, path: Path_, pattern: re.Pattern):
    if isinstance(node, str):
        for _ in pattern.findall(node):
            yield path
    elif isinstance(node, dict):
        for name, value in node.items():
            for _ in pattern.findall(name):
                yield path + (name,)
            yield from _occurrences(value, path + (name,), pattern)
    elif isinstance(node, list):
        for i, value in enumerate(node):
            yield from _occurrences(value, path + (i,), pattern)


def path_text(path: Path_) -> str:
    out = ""
    for part in path:
        out += f"[{part}]" if isinstance(part, int) else f"{'.' if out else ''}{part}"
    return out
