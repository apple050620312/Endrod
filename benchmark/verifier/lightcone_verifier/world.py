"""唯讀掃描整個世界資料夾，收集追蹤物品與所有實體。

目錄結構依據 Minecraft 26.3：dimensions/<命名空間>/<名稱>/{region,entities,poi}、players/data、data、level.dat。
"""

from __future__ import annotations

import math
import os
import re
import zlib
from collections import defaultdict
from dataclasses import dataclass, field
from pathlib import Path, PurePosixPath

from . import nbt
from .findings import FAIL, INCONCLUSIVE, Findings
from .items import FoundItem, ItemSearch, make_pattern, path_text
from .region import EXTERNAL_NAME, REGION_NAME, ChunkError, RawChunk, decompress, read_region

DATA_VERSION = 5023
STORAGES = ("region", "entities", "poi")
# 這些欄位很大而且不放物品；內容仍會用原始位元組搜尋一次。
BULKY = frozenset(("sections", "Heightmaps", "structures", "PostProcessing", "block_ticks", "fluid_ticks", "blending_data", "CarvingMasks"))
_UUID = r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
PLAYER_NAME = re.compile(rf"({_UUID})\.dat")
UNFINISHED = re.compile(rf"tmp\d+\.tmp|level\d+\.dat|{_UUID}-\d+\.dat")
DAMAGED = re.compile(r".*\.mca\..*\.backup|.*_corrupted_.*")


@dataclass
class FoundEntity:
    uuid: str
    type: str
    place: dict


@dataclass
class Scan:
    items: list[FoundItem] = field(default_factory=list)
    entities: list[FoundEntity] = field(default_factory=list)
    # 含有追蹤物品的區塊裡，每個方塊實體的位置與種類。
    blocks: dict[tuple[str, int, int, int], str] = field(default_factory=dict)
    unknown_items: set[str] = field(default_factory=set)
    readable: bool = True
    chunks: dict[str, int] = field(default_factory=lambda: dict.fromkeys(STORAGES, 0))
    players: int = 0


def is_locked(world: Path) -> bool:
    """伺服器執行期間會鎖住 session.lock。"""
    try:
        with open(world / "session.lock", "rb") as handle:
            if os.name == "nt":
                handle.read(1)  # Windows 的檔案鎖會直接讓讀取失敗
            else:
                import fcntl

                fcntl.lockf(handle, fcntl.LOCK_SH | fcntl.LOCK_NB)
    except FileNotFoundError:
        return False
    except OSError:
        return True
    return False


def snapshot(world: Path) -> dict[str, tuple[int, int]]:
    out = {}
    for folder, _, names in os.walk(world):
        for name in names:
            path = Path(folder, name)
            stat = path.stat()
            out[path.relative_to(world).as_posix()] = (stat.st_size, stat.st_mtime_ns)
    return out


class Scanner:
    def __init__(self, world: Path, items: set[str], findings: Findings):
        self.world = world
        self.findings = findings
        self.tracked = frozenset(items)
        self.pattern = make_pattern(items)
        self.names = {item: item.encode() for item in items}
        self.raw_pattern = re.compile(self.pattern.pattern.encode())
        self.scan = Scan()

    # ---------------------------------------------------------------- 回報

    def unreadable(self, message: str, place: dict) -> None:
        self.scan.readable = False
        self.findings.add(INCONCLUSIVE, "save", "unreadable", message, place)

    def suspicious(self, category: str, code: str, message: str, place: dict, **details) -> None:
        self.findings.add(INCONCLUSIVE, category, code, message, place, **details)

    # ---------------------------------------------------------------- 檔案

    def run(self) -> Scan:
        if not (self.world / "level.dat").is_file():
            self.unreadable("找不到 level.dat，這裡不是世界資料夾或世界已經損壞", {"file": "level.dat"})
            return self.scan
        if is_locked(self.world):
            self.unreadable("session.lock 被鎖住，伺服器還在執行，存檔可能正在變動", {"file": "session.lock"})
            return self.scan
        before = snapshot(self.world)
        self.level()
        regions = 0
        external: dict[str, list[str]] = defaultdict(list)
        for name in sorted(before):
            path = PurePosixPath(name)
            storage = _storage(path)
            if storage and REGION_NAME.fullmatch(path.name):
                regions += storage[1] == "region"
                self.region(name, *storage, external)
            elif storage and EXTERNAL_NAME.fullmatch(path.name):
                external[name]  # 先登記，全部讀完再檢查有沒有人使用
            elif path.suffix in (".mca", ".mcc"):
                self.unreadable("region 檔放在不認得的位置，沒有檢查內容", {"file": name})
            elif UNFINISHED.fullmatch(path.name) and (storage or path.parent.as_posix() in (".", "players/data")):
                self.unreadable("寫到一半的暫存檔，存檔沒有完成", {"file": name})
            elif DAMAGED.fullmatch(path.name) and (storage or path.parent.as_posix() in (".", "players/data")):
                self.unreadable("伺服器執行期間曾經判定檔案損壞而留下備份", {"file": name})
            elif path.parent.as_posix() == "players/data" and path.suffix == ".dat":
                self.player(name, path)
            elif path.suffix == ".dat" and "data" in path.parts[:-1]:
                self.other_data(name)
        for name, users in external.items():
            if not users:
                self.suspicious("save", "orphan_external", "外部區塊檔沒有任何區塊使用", {"file": name})
        if regions == 0:
            self.unreadable("沒有任何 region 檔", {"file": "dimensions"})
        after = snapshot(self.world)
        for name in sorted(before.keys() | after.keys()):
            if before.get(name) != after.get(name):
                self.unreadable("掃描期間檔案有變動，結果不可信", {"file": name})
        return self.scan

    def read_gzip(self, name: str) -> bytes:
        return decompress(1, (self.world / name).read_bytes())

    def level(self) -> None:
        place = {"file": "level.dat"}
        try:
            data = nbt.parse(self.read_gzip("level.dat")).get("Data")
        except (ChunkError, nbt.NbtError) as exc:
            self.unreadable(f"level.dat 無法讀取：{exc}", place)
            return
        if not isinstance(data, dict):
            self.unreadable("level.dat 沒有 Data", place)
        else:
            self.version(data, place)

    def version(self, root: dict, place: dict) -> bool:
        version = root.get("DataVersion")
        if version != DATA_VERSION:
            self.unreadable(f"DataVersion 是 {version}，這個工具只支援 {DATA_VERSION}", place)
        return version == DATA_VERSION

    def other_data(self, name: str) -> None:
        """地圖、計分板等資料不應該有追蹤物品；出現就代表有我們不認得的存放位置。"""
        try:
            data = self.read_gzip(name)
        except ChunkError as exc:
            self.unreadable(f"資料檔無法讀取：{exc}", {"file": name})
            return
        for item in self.items_in(data):
            self.unknown(item, 1, {"file": name}, "這個檔案")

    # ---------------------------------------------------------------- 物品

    def items_in(self, data: bytes) -> list[str]:
        return [item for item, raw in self.names.items() if raw in data and self.raw_pattern.search(data)]

    def unknown(self, item: str | None, count: int, place: dict, where: str) -> None:
        self.scan.unknown_items |= {item} if item else self.tracked
        self.suspicious("items", "unknown_structure", f"{where} 有 {count} 處提到 {item or '追蹤物品'}，但不是已知的物品欄位，無法判定數量", place, item=item)

    def finish_items(self, search: ItemSearch, root: dict, data: bytes, place_of) -> None:
        """收下已知物品，並確認原始資料裡沒有其他地方提到追蹤物品。"""
        self.scan.items += search.found
        for row, why in search.lost:
            self.findings.add(FAIL, "items", "unloadable_item", f"{row.holder} 裡的 {row.item} × {row.count} 載入時會消失：{why}",
                              row.place, item=row.item, path=path_text(row.path))
        paths, total = search.unexplained(root)
        for path in paths:
            place = {**place_of(path), "path": path_text(path)}
            text = str(_follow(root, path))
            item = next((i for i in self.tracked if i in text or i in str(path[-1])), None)
            self.unknown(item, 1, place, place.pop("holder", "這個位置"))
        hidden = len(self.raw_pattern.findall(data)) - total
        if hidden:
            self.unknown(None, hidden, place_of(()), "沒有解析的欄位")

    # ---------------------------------------------------------------- 區塊

    def region(self, name: str, world: str, storage: str, external: dict[str, list[str]]) -> None:
        base = {"world": world, "file": name}
        try:
            chunks, problems = read_region(self.world / name)
        except OSError as exc:
            self.unreadable(f"region 檔無法開啟：{exc.strerror}", base)
            return
        for problem in problems:
            self.unreadable(problem, base)
        for chunk in chunks:
            self.scan.chunks[storage] += 1
            place = {**base, "chunk": [chunk.x, chunk.z]}
            if chunk.external:
                external[str(PurePosixPath(name).parent / chunk.external)].append(name)
            if chunk.problem:
                self.unreadable(f"{storage} 區塊損壞：{chunk.problem}", place)
                continue
            try:
                root = nbt.parse(chunk.data, BULKY if storage == "region" else frozenset())
            except nbt.NbtError as exc:
                self.unreadable(f"{storage} 區塊的 NBT 損壞：{exc}", place)
                continue
            if self.version(root, place):
                getattr(self, f"{storage}_chunk")(chunk, root, place)

    def stored_at(self, chunk: RawChunk, stored, place: dict) -> bool:
        if stored == (chunk.x, chunk.z):
            return True
        self.unreadable(f"檔頭指到別的區塊的資料，內容寫的座標是 {stored}", place)
        return False

    def region_chunk(self, chunk: RawChunk, root: dict, place: dict) -> None:
        blocks = root.get("block_entities")
        if not self.stored_at(chunk, (root.get("xPos"), root.get("zPos")), place):
            return
        if not isinstance(blocks, list) or not all(isinstance(b, dict) for b in blocks):
            self.unreadable("區塊沒有 block_entities，或格式不認得", place)
            return
        search = ItemSearch(self.pattern, self.tracked)
        relevant = bool(self.items_in(chunk.data))
        places = []
        seen: set[tuple] = set()
        for i, block in enumerate(blocks):
            pos = (block.get("x"), block.get("y"), block.get("z"))
            where = {**place, "pos": list(pos)}
            places.append(where)
            kind = block.get("id")
            if not all(isinstance(v, int) for v in pos) or not isinstance(kind, str):
                where.pop("pos")
                self.suspicious("save", "bad_block_entity", f"第 {i} 個方塊實體沒有座標或種類", where)
                continue
            if (pos[0] >> 4, pos[2] >> 4) != (chunk.x, chunk.z):
                self.suspicious("save", "misplaced_block_entity", f"{kind} 的座標不在這個區塊內", where)
            if pos in seen:
                self.suspicious("save", "duplicate_block_entity", f"同一格有兩個方塊實體，其中一個是 {kind}", where)
            seen.add(pos)
            if relevant:
                self.scan.blocks[place["world"], *pos] = kind
                search.block_entity(block, ("block_entities", i), where)

        # 還沒完全生成的區塊會把實體存在這裡。
        inner = root.get("entities", [])
        self.entity_list(inner, ("entities",), place, (chunk.x, chunk.z), search if relevant else None)
        if relevant:
            def place_of(path):
                if len(path) > 1 and path[0] == "block_entities":
                    return {**places[path[1]], "holder": str(blocks[path[1]].get("id"))}
                return _entity_place(root, path, place)

            self.finish_items(search, root, chunk.data, place_of)

    def entities_chunk(self, chunk: RawChunk, root: dict, place: dict) -> None:
        stored = root.get("Position")
        if not self.stored_at(chunk, stored.ints() if isinstance(stored, nbt.IntArray) else None, place):
            return
        search = ItemSearch(self.pattern, self.tracked) if self.items_in(chunk.data) else None
        self.entity_list(root.get("Entities"), ("Entities",), place, (chunk.x, chunk.z), search)
        if search:
            self.finish_items(search, root, chunk.data, lambda path: _entity_place(root, path, place))

    def poi_chunk(self, chunk: RawChunk, root: dict, place: dict) -> None:
        sections = root.get("Sections")
        if not isinstance(sections, dict):
            self.unreadable("poi 區塊沒有 Sections", place)
            return
        seen = set()
        for section in sections.values():
            for record in section.get("Records", []) if isinstance(section, dict) else []:
                raw = record.get("pos") if isinstance(record, dict) else None
                pos = raw.ints() if isinstance(raw, nbt.IntArray) else ()
                if len(pos) != 3:
                    self.suspicious("save", "bad_poi", "poi 紀錄沒有座標", place)
                elif (pos[0] >> 4, pos[2] >> 4) != (chunk.x, chunk.z) or pos in seen:
                    self.suspicious("save", "bad_poi", "poi 紀錄重複，或座標不在這個區塊內", {**place, "pos": list(pos)})
                seen.add(pos)

    # ---------------------------------------------------------------- 實體

    def entity_list(self, nodes, path: tuple, place: dict, chunk: tuple[int, int] | None, search: ItemSearch | None) -> None:
        if not isinstance(nodes, list) or not all(isinstance(e, dict) for e in nodes):
            self.unreadable("實體清單不存在，或格式不認得", place)
            return
        for i, node in enumerate(nodes):
            self.entity(node, path + (i,), place, chunk, search)

    def entity(self, node: dict, path: tuple, place: dict, chunk: tuple[int, int] | None, search: ItemSearch | None) -> None:
        kind, pos = node.get("id"), node.get("Pos")
        valid = isinstance(pos, list) and len(pos) == 3 and all(isinstance(v, float) and math.isfinite(v) for v in pos)
        where = {**place, "pos": pos} if valid else place
        uuid = nbt.format_uuid(node.get("UUID"))
        if not isinstance(kind, str) or uuid is None or not valid:
            self.suspicious("entities", "bad_entity", f"實體 {kind} 的種類、UUID 或座標不完整", {**where, "path": path_text(path)})
        if isinstance(kind, str) and uuid:
            self.scan.entities.append(FoundEntity(uuid, kind, where))
        if chunk and valid:
            actual = (math.floor(pos[0]) >> 4, math.floor(pos[2]) >> 4)
            if actual != chunk:
                # region 化的伺服器載入時會略過這種實體，等於下次開服就消失。
                self.findings.add(FAIL, "entities", "misplaced_entity",
                                  f"{kind} {uuid} 存在區塊 {chunk}，座標卻在區塊 {actual}，載入時會被丟棄", where, entity=uuid)
        if search:
            search.entity(node, path, where)
        if "Passengers" in node:
            # 乘客跟著載具一起存，載入時會被移回載具的位置，所以不檢查所屬區塊。
            self.entity_list(node["Passengers"], path + ("Passengers",), place, None, search)

    # ---------------------------------------------------------------- 玩家

    def player(self, name: str, path: PurePosixPath) -> None:
        place = {"file": name}
        match = PLAYER_NAME.fullmatch(path.name)
        if not match:
            self.unreadable("玩家資料的檔名不認得", place)
            return
        try:
            data = self.read_gzip(name)
            root = nbt.parse(data)
        except (ChunkError, nbt.NbtError) as exc:
            self.unreadable(f"玩家資料損壞：{exc}", place)
            return
        if not self.version(root, place):
            return
        self.scan.players += 1
        place["player"] = match[1]
        if nbt.format_uuid(root.get("UUID")) != match[1]:
            self.unreadable("玩家資料的 UUID 和檔名不同", place)
            return
        pos = root.get("Pos")
        if isinstance(pos, list) and len(pos) == 3:
            place["pos"] = pos
        search = ItemSearch(self.pattern, self.tracked) if self.items_in(data) else None
        if search:
            search.player(root, place)
        vehicle = root.get("RootVehicle")
        if vehicle is not None:
            node = vehicle.get("Entity") if isinstance(vehicle, dict) else None
            self.entity_list([node], ("RootVehicle", "Entity"), place, None, None)
            if search and isinstance(node, dict):
                self._search_nested(search, node, ("RootVehicle", "Entity"), place)
        self.entity_list(root.get("ender_pearls", []), ("ender_pearls",), place, None, search)
        for side in ("ShoulderEntityLeft", "ShoulderEntityRight"):
            if root.get(side):
                self.entity_list([root[side]], (side,), place, None, None)
        if search:
            self.finish_items(search, root, data, lambda path: {**place, "holder": "玩家資料"})

    def _search_nested(self, search: ItemSearch, node: dict, path: tuple, place: dict) -> None:
        search.entity(node, path, place)
        for i, rider in enumerate(node.get("Passengers", [])):
            self._search_nested(search, rider, path + ("Passengers", i), place)


def _storage(path: PurePosixPath) -> tuple[str, str] | None:
    """dimensions/<命名空間>/<名稱…>/<region|entities|poi>/<檔名> → (世界, 種類)。"""
    parts = path.parts
    if len(parts) >= 5 and parts[0] == "dimensions" and parts[-2] in STORAGES:
        return f"{parts[1]}:{'/'.join(parts[2:-2])}", parts[-2]
    return None


def _follow(root, path: tuple):
    node = root
    for part in path:
        try:
            node = node[part]
        except (KeyError, IndexError, TypeError):
            return ""
    return node if isinstance(node, str) else ""


def _entity_place(root: dict, path: tuple, place: dict) -> dict:
    """找出 path 所在的最內層實體。"""
    node, best = root, dict(place)
    for part in path:
        try:
            node = node[part]
        except (KeyError, IndexError, TypeError):
            break
        if isinstance(node, dict) and "UUID" in node and isinstance(node.get("Pos"), list):
            best.update(pos=node["Pos"], holder=str(node.get("id")))
    return best
