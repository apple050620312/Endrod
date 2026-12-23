"""測試用的存檔產生器。和被測程式各自實作格式，不共用程式碼。"""

from __future__ import annotations

import gzip
import json
import struct
import zlib
from pathlib import Path

DATA_VERSION = 5023
IRON, GOLD, COW = "minecraft:iron_ingot", "minecraft:gold_ingot", "minecraft:cow"
OVERWORLD = "dimensions/minecraft/overworld"


class Byte(int):
    pass


class Ints(tuple):
    pass


class Longs(tuple):
    pass


# ---------------------------------------------------------------- NBT


def _tag(value) -> int:
    for kind, tag in ((Byte, 1), (Ints, 11), (Longs, 12), (int, 3), (float, 6), (str, 8), (dict, 10), (list, 9)):
        if isinstance(value, kind):
            return tag
    raise TypeError(type(value))


def _text(value: str) -> bytes:
    raw = value.encode()
    return struct.pack(">H", len(raw)) + raw


def _payload(value) -> bytes:
    tag = _tag(value)
    if tag == 1:
        return struct.pack(">b", value)
    if tag == 3:
        return struct.pack(">i", value)
    if tag == 6:
        return struct.pack(">d", value)
    if tag == 8:
        return _text(value)
    if tag == 11:
        return struct.pack(f">i{len(value)}i", len(value), *value)
    if tag == 12:
        return struct.pack(f">i{len(value)}q", len(value), *value)
    if tag == 10:
        return b"".join(bytes([_tag(v)]) + _text(k) + _payload(v) for k, v in value.items()) + b"\0"
    inner = {_tag(v) for v in value}
    if len(inner) > 1:  # 混合型別的 list 以 {"": 值} 包裝
        value, inner = [v if isinstance(v, dict) else {"": v} for v in value], {10}
    return struct.pack(">bi", inner.pop() if inner else 0, len(value)) + b"".join(map(_payload, value))


def nbt(root: dict) -> bytes:
    return b"\x0a\0\0" + _payload(root)


# ---------------------------------------------------------------- 壓縮與 region 檔


def _xxh32(data: bytes) -> int:
    p1, p2, p3, p4, p5, m = 0x9E3779B1, 0x85EBCA77, 0xC2B2AE3D, 0x27D4EB2F, 0x165667B1, 0xFFFFFFFF
    rot = lambda v, n: ((v << n) | (v >> (32 - n))) & m  # noqa: E731
    seed, i = 0x9747B28C, 0
    if len(data) >= 16:
        acc = [(seed + p1 + p2) & m, (seed + p2) & m, seed, (seed - p1) & m]
        while i + 16 <= len(data):
            for lane in range(4):
                word = int.from_bytes(data[i : i + 4], "little")
                acc[lane] = rot((acc[lane] + word * p2) & m, 13) * p1 & m
                i += 4
        h = sum(rot(v, n) for v, n in zip(acc, (1, 7, 12, 18))) & m
    else:
        h = (seed + p5) & m
    h = (h + len(data)) & m
    while i + 4 <= len(data):
        h = rot((h + int.from_bytes(data[i : i + 4], "little") * p3) & m, 17) * p4 & m
        i += 4
    for byte in data[i:]:
        h = rot((h + byte * p5) & m, 11) * p1 & m
    h = (h ^ h >> 15) * p2 & m
    h = (h ^ h >> 13) * p3 & m
    return h ^ h >> 16


def lz4_literals(data: bytes) -> bytes:
    """只用 literal 的合法 LZ4Block 串流；真正的壓縮輸出另外用 fixtures 測試。"""
    out = b""
    for start in range(0, len(data), 65536):
        part = data[start : start + 65536]
        n = len(part)
        body = bytes([min(n, 15) << 4]) + (b"\xff" * ((n - 15) // 255) + bytes([(n - 15) % 255]) if n >= 15 else b"") + part
        out += b"LZ4Block" + struct.pack("<BiiI", 0x26, len(body), n, _xxh32(part) & 0x0FFFFFFF) + body
    return out + b"LZ4Block" + struct.pack("<BiiI", 0x16, 0, 0, 0)


COMPRESS = {1: gzip.compress, 2: zlib.compress, 3: bytes, 4: lz4_literals}


def write_regions(folder: Path, chunks: dict[tuple[int, int], dict | bytes], kind: int = 2, external=()) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    regions: dict[tuple[int, int], dict] = {}
    for (x, z), root in chunks.items():
        regions.setdefault((x >> 5, z >> 5), {})[x, z] = root
    for (rx, rz), members in regions.items():
        header, body, sector = bytearray(8192), b"", 2
        for (x, z), root in members.items():
            packed = COMPRESS[kind](root if isinstance(root, bytes) else nbt(root))
            if (x, z) in external:
                (folder / f"c.{x}.{z}.mcc").write_bytes(packed)
                record = struct.pack(">iB", 1, kind | 128)
            else:
                record = struct.pack(">iB", len(packed) + 1, kind) + packed
            sectors = -(-len(record) // 4096)
            index = 4 * ((x & 31) + (z & 31) * 32)
            struct.pack_into(">I", header, index, sector << 8 | sectors)
            struct.pack_into(">I", header, 4096 + index, 1)
            body += record.ljust(sectors * 4096, b"\0")
            sector += sectors
        (folder / f"r.{rx}.{rz}.mca").write_bytes(bytes(header) + body)


# ---------------------------------------------------------------- 內容


def uuid_text(number: int) -> str:
    return f"{number:08x}-0000-4000-8000-{number:012x}"


def uuid_ints(text: str) -> Ints:
    return Ints(struct.unpack(">4i", bytes.fromhex(text.replace("-", ""))))


def stack(item: str, count: int, **components) -> dict:
    out = {"id": item, "count": count}
    if components:
        out["components"] = {f"minecraft:{k}": v for k, v in components.items()}
    return out


def slot(number: int, item: dict) -> dict:
    return {"Slot": Byte(number if number < 128 else number - 256), **item}


def shulker(*items: dict) -> dict:
    return stack("minecraft:shulker_box", 1, container=[{"slot": i, "item": item} for i, item in enumerate(items)])


def block(kind: str, x: int, y: int, z: int, **fields) -> dict:
    return {"id": f"minecraft:{kind}", "x": x, "y": y, "z": z, "components": {}, **fields}


def entity(kind: str, uuid: str, x: float, y: float, z: float, **fields) -> dict:
    return {"id": f"minecraft:{kind}", "UUID": uuid_ints(uuid), "Pos": [float(x), float(y), float(z)], "Motion": [0.0, 0.0, 0.0], **fields}


def region_chunk(x: int, z: int, blocks: list | None = None, sections: list | None = None) -> dict:
    return {"DataVersion": DATA_VERSION, "xPos": x, "yPos": -4, "zPos": z, "Status": "minecraft:full",
            "sections": sections or [{"Y": Byte(0), "block_states": {"palette": [{"id": "minecraft:stone"}]}}],
            "block_entities": blocks or [], "Heightmaps": {"WORLD_SURFACE": Longs(range(37))},
            "structures": {"References": {}, "starts": {}}, "PostProcessing": [[] for _ in range(24)]}


class Save:
    """可以在寫入磁碟前任意修改的存檔。預設是 S8 情境的正確結果。"""

    def __init__(self, params: dict):
        self.params = params
        self.region: dict[tuple[int, int], dict | bytes] = {}
        self.entities: dict[tuple[int, int], dict | bytes] = {}
        self.poi: dict[tuple[int, int], dict | bytes] = {}
        self.nether: dict[tuple[int, int], dict | bytes] = {(0, 0): region_chunk(0, 0)}
        self.players: dict[str, dict] = {}
        self.level = {"Data": {"DataVersion": DATA_VERSION, "LevelName": "world"}}
        self.external: set[tuple[int, int]] = set()
        self.kind = 2
        self.mobs: list[dict] = []
        start, far = params["offsetChunks"], params["offsetChunks"] + params["separationChunks"]
        toward = params["rigs"]["towardOtherChunks"]
        self.rig_chunks = {"siteA": (start + toward, 0), "siteB": (far - toward, 0)}
        for center in (start, far):
            for x in range(center - 4, center + 5):
                for z in range(-3, 4):
                    self.region[x, z] = region_chunk(x, z)
        for site, (cx, cz) in self.rig_chunks.items():
            self.region[cx, cz]["block_entities"] = [b for i in range(params["rigs"]["hoppersPerSite"]) for b in self.loop(cx, cz, i)]
        for number in range(2 * params["trackedMobs"]["perSite"]):
            site, center = ("siteA", start) if number < params["trackedMobs"]["perSite"] else ("siteB", far)
            cx, cz = center - 2 + number % 5, number // 5 % 5 - 2
            uuid = uuid_text(number + 1)
            self.mobs.append({"uuid": uuid, "type": params["trackedMobs"]["type"], "site": site})
            self.add_entity(entity("cow", uuid, cx * 16 + 3.5, 64, cz * 16 + 9.25))
        drop = params["itemDrop"]
        for i in range(params["groups"][2]["players"]):
            uuid = uuid_text(0xF000 + i)
            stacks = [slot(n, stack(drop["item"], drop["stackCount"])) for n in range(drop["stacksPerPlayer"] - 1)]
            self.players[uuid] = {"DataVersion": DATA_VERSION, "UUID": uuid_ints(uuid), "Pos": [8.0, 64.0, 8.0], "Inventory": stacks,
                                  "EnderItems": [], "recipeBook": {"recipes": ["minecraft:gold_ingot_from_nuggets"]}}
            # 每人留一疊在地上。
            self.add_entity(entity("item", uuid_text(0xE000 + i), 8.5 + i, 64, 8.5, Item=stack(drop["item"], drop["stackCount"]), Age=5))

    def loop(self, cx: int, cz: int, number: int) -> list[dict]:
        x, y, z = cx * 16 + number % 4 * 4, 80, cz * 16 + number // 4 * 4
        item, total = self.params["rigs"]["hopperItem"], self.params["rigs"]["hopperItemsPerRig"]
        return [block("barrel", x, y, z, Items=[slot(0, stack(item, 64)), slot(1, stack(item, total - 64 - 21))]),
                block("hopper", x + 1, y, z, Items=[slot(0, stack(item, 1))], TransferCooldown=3),
                block("barrel", x + 1, y, z + 1, Items=[slot(4, stack(item, 20))]),
                block("hopper", x, y, z + 1, Items=[], TransferCooldown=0)]

    def add_entity(self, node: dict, chunk: tuple[int, int] | None = None) -> dict:
        x, _, z = node["Pos"]
        chunk = chunk or (int(x // 16), int(z // 16))
        root = self.entities.setdefault(chunk, {"DataVersion": DATA_VERSION, "Position": Ints(chunk), "Entities": []})
        root["Entities"].append(node)
        return node

    def add_block(self, node: dict) -> dict:
        self.region[node["x"] >> 4, node["z"] >> 4]["block_entities"].append(node)
        return node

    def write(self, world: Path) -> Path:
        for storage in ("region", "entities", "poi"):
            external = {c for name, c in self.external if name == storage}
            write_regions(world / OVERWORLD / storage, getattr(self, storage), self.kind, external)
        write_regions(world / "dimensions/minecraft/the_nether/region", self.nether, self.kind)
        (world / "players/data").mkdir(parents=True)
        for uuid, root in self.players.items():
            (world / f"players/data/{uuid}.dat").write_bytes(gzip.compress(nbt(root)))
        (world / "data/minecraft").mkdir(parents=True)
        (world / "data/minecraft/scoreboard.dat").write_bytes(gzip.compress(nbt({"DataVersion": DATA_VERSION, "data": {}})))
        (world / "level.dat").write_bytes(gzip.compress(nbt(self.level)))
        (world / "session.lock").write_bytes("☃".encode())
        return world


# ---------------------------------------------------------------- run 目錄


def write_run(run_dir: Path, save: Save, contract: Path, *, buckets: int = 48) -> dict:
    """寫出 verifier 需要的檔案，回傳 run.json 的內容供測試修改。"""
    params, rigs = save.params, save.params["rigs"]
    run = json.loads((contract / "examples/run-dir/run.json").read_text(encoding="utf-8"))
    scenario = json.loads((contract / "scenarios/S8.default.json").read_text(encoding="utf-8"))
    scenario["params"] = params
    scenario["timing"]["measureSeconds"] = buckets * 5
    groups, first = [], 0
    for group in params["groups"]:
        groups.append({"name": group["name"], "firstBot": first, "count": group["players"]})
        first += group["players"]
    end = 95000 + buckets * 5000
    run.update(runId="001_A_S8-test", comparisonId="2026-12-28_folia-vs-lightcone_S8")
    run["scenario"].update(id="S8", params=params)
    run["load"].update(bots=first, groups=groups)
    run["timing"]["measureSeconds"] = buckets * 5
    run["steps"][0].update(params={}, measureEndT=end, precheck=[], postcheck=[])
    # 產生器只寫 verifier 會用到的檔案，所以標成無效的 run，契約才不會要求其他檔案。
    run["validity"].update(status="invalid", reasons=["background_cpu"])

    players = []
    for bucket in range(buckets):
        merged = bucket % 4 >= 2
        for number in range(first):
            in_b = groups[1]["firstBot"] <= number < groups[2]["firstBot"]
            players.append({"t": 100000 + bucket * 5000, "step": 0, "bucket": bucket, "player": f"b{number:04d}", "ticks": 100, "seconds": 5.0,
                            "regionId": "w0:2" if in_b and not merged else "w0:1", "regionChanges": 0, "x": 8, "z": 8})
    ticks = buckets * 100
    lines = [{"t": end, "step": 0, "rigId": f"{kind}-{site}-{i:02d}", "kind": kind, "site": site, "ticks": ticks,
              "count": ticks // rigs[period], "periodTicks": rigs[period]}
             for kind, number, period in (("clock", "clocksPerSite", "clockPeriodTicks"), ("hopper", "hoppersPerSite", "hopperPeriodTicks"))
             for site in ("siteA", "siteB") for i in range(rigs[number])]
    drop = params["itemDrop"]
    manifest = {"schemaVersion": 1, "runId": run["runId"], "t": 90000,
                "trackedItems": [{"item": rigs["hopperItem"], "count": 2 * rigs["hoppersPerSite"] * rigs["hopperItemsPerRig"]},
                                 {"item": drop["item"], "count": params["groups"][2]["players"] * drop["stacksPerPlayer"] * drop["stackCount"]}],
                "trackedEntities": save.mobs}
    run_dir.mkdir(parents=True, exist_ok=True)
    write_json(run_dir / "run.json", run)
    write_json(run_dir / "scenario.json", scenario)
    write_json(run_dir / "manifest.json", manifest)
    write_lines(run_dir / "players.ndjson", players)
    write_lines(run_dir / "rigs.ndjson", lines)
    return run


def write_json(path: Path, document) -> None:
    path.write_text(json.dumps(document, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")


def write_lines(path: Path, rows: list[dict]) -> None:
    path.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8", newline="\n")
