"""NBT 讀取器。只讀不寫，格式有任何不合理就丟出 NbtError，不猜測內容。"""

from __future__ import annotations

import struct
import sys

MAX_DEPTH = 512
# 每一層巢狀最多用到三層函式呼叫。
sys.setrecursionlimit(max(sys.getrecursionlimit(), MAX_DEPTH * 3 + 1000))

_U16 = struct.Struct(">H").unpack_from
_I32 = struct.Struct(">i").unpack_from
_FIXED = {1: 1, 2: 2, 3: 4, 4: 8, 5: 4, 6: 8}
_NUMBER = {
    1: struct.Struct(">b").unpack_from,
    2: struct.Struct(">h").unpack_from,
    3: _I32,
    4: struct.Struct(">q").unpack_from,
    5: struct.Struct(">f").unpack_from,
    6: struct.Struct(">d").unpack_from,
}
_ARRAY_WIDTH = {7: 1, 11: 4, 12: 8}


class NbtError(ValueError):
    """NBT 內容不完整或格式錯誤。"""


class ByteArray(bytes):
    pass


class IntArray(bytes):
    def ints(self) -> tuple[int, ...]:
        return struct.unpack(f">{len(self) // 4}i", self)


class LongArray(bytes):
    pass


_ARRAY_TYPE = {7: ByteArray, 11: IntArray, 12: LongArray}


def _decode(raw: bytes) -> str:
    try:
        text = raw.decode("utf-8")
        if b"\xf0" not in raw and "\x00" not in text:
            return text
    except UnicodeDecodeError:
        pass
    # Java 的 modified UTF-8：NUL 寫成 C0 80，輔助平面字元寫成兩個三位元組的代理字元。
    try:
        text = raw.replace(b"\xc0\x80", b"\x00").decode("utf-8", "surrogatepass")
        return text.encode("utf-16-be", "surrogatepass").decode("utf-16-be", "replace")
    except UnicodeDecodeError as exc:
        raise NbtError(f"字串不是合法的 modified UTF-8：{exc}") from None


class _Reader:
    def __init__(self, data: bytes, skip: frozenset[str]):
        self.data = data
        self.skip_names = skip
        self.names: dict[bytes, str] = {}

    def string(self, pos: int) -> tuple[bytes, int]:
        start = pos + 2
        end = start + _U16(self.data, pos)[0]
        raw = self.data[start:end]
        if len(raw) != end - start:
            raise NbtError(f"字串在位移 {pos} 處被截斷")
        return raw, end

    def compound(self, pos: int, depth: int) -> tuple[dict, int]:
        if depth > MAX_DEPTH:
            raise NbtError(f"巢狀超過 {MAX_DEPTH} 層")
        out: dict = {}
        data, names = self.data, self.names
        while True:
            tag = data[pos]
            if tag == 0:
                return out, pos + 1
            raw, pos = self.string(pos + 1)
            name = names.get(raw)
            if name is None:
                name = names[raw] = _decode(raw)
            if name in out:
                raise NbtError(f"同一個 compound 有重複的欄位 {name!r}")
            if depth == 1 and name in self.skip_names:
                out[name] = None
                pos = self.skip(tag, pos, depth)
            else:
                out[name], pos = self.value(tag, pos, depth)

    def value(self, tag: int, pos: int, depth: int):
        if tag in _NUMBER:
            return _NUMBER[tag](self.data, pos)[0], pos + _FIXED[tag]
        if tag == 8:
            raw, pos = self.string(pos)
            return _decode(raw), pos
        if tag == 10:
            return self.compound(pos, depth + 1)
        if tag == 9:
            return self.list(pos, depth + 1)
        if tag in _ARRAY_WIDTH:
            start, end = self.array(tag, pos)
            return _ARRAY_TYPE[tag](self.data[start:end]), end
        raise NbtError(f"位移 {pos} 處有未知的 tag 類型 {tag}")

    def array(self, tag: int, pos: int) -> tuple[int, int]:
        count = _I32(self.data, pos)[0]
        end = pos + 4 + count * _ARRAY_WIDTH[tag]
        if count < 0 or end > len(self.data):
            raise NbtError(f"位移 {pos} 處的陣列長度 {count} 不合理")
        return pos + 4, end

    def list_header(self, pos: int, depth: int) -> tuple[int, int, int]:
        if depth > MAX_DEPTH:
            raise NbtError(f"巢狀超過 {MAX_DEPTH} 層")
        tag, count = self.data[pos], _I32(self.data, pos + 1)[0]
        if count < 0 or count > len(self.data) or (tag == 0 and count):
            raise NbtError(f"位移 {pos} 處的 list 長度 {count}、類型 {tag} 不合理")
        return tag, count, pos + 5

    def list(self, pos: int, depth: int) -> tuple[list, int]:
        tag, count, pos = self.list_header(pos, depth)
        out = []
        for _ in range(count):
            item, pos = self.value(tag, pos, depth)
            # 型別不一致的 list 會把每個元素包成 {"": 值}。
            if tag == 10 and len(item) == 1 and "" in item:
                item = item[""]
            out.append(item)
        return out, pos

    def skip(self, tag: int, pos: int, depth: int) -> int:
        """略過一個值，但仍檢查長度與類型。"""
        data = self.data
        if tag in _FIXED:
            return pos + _FIXED[tag]
        if tag == 8:
            return pos + 2 + _U16(data, pos)[0]
        if tag in _ARRAY_WIDTH:
            return self.array(tag, pos)[1]
        if tag == 9:
            inner, count, pos = self.list_header(pos, depth + 1)
            if inner in _FIXED:
                return pos + count * _FIXED[inner]
            for _ in range(count):
                pos = self.skip(inner, pos, depth + 1)
            return pos
        if tag == 10:
            if depth >= MAX_DEPTH:
                raise NbtError(f"巢狀超過 {MAX_DEPTH} 層")
            while (inner := data[pos]) != 0:
                pos = self.skip(inner, pos + 3 + _U16(data, pos + 1)[0], depth + 1)
            return pos + 1
        raise NbtError(f"位移 {pos} 處有未知的 tag 類型 {tag}")


def parse(data: bytes, skip: frozenset[str] = frozenset()) -> dict:
    """讀取一份根節點是 compound 的 NBT。skip 是根節點下不需要內容的欄位，值會是 None。"""
    try:
        if data[0] != 10:
            raise NbtError(f"根節點類型是 {data[0]}，不是 compound")
        reader = _Reader(data, skip)
        _, pos = reader.string(1)
        root, end = reader.compound(pos, 1)
    except (IndexError, struct.error):
        raise NbtError("NBT 在結束之前就沒有資料了") from None
    if end > len(data):
        raise NbtError("NBT 在結束之前就沒有資料了")
    return root


def format_uuid(value) -> str | None:
    """實體的 UUID 是四個 int；不是這個格式時回傳 None。"""
    if not isinstance(value, IntArray) or len(value) != 16:
        return None
    text = value.hex()
    return f"{text[:8]}-{text[8:12]}-{text[12:16]}-{text[16:20]}-{text[20:]}"
