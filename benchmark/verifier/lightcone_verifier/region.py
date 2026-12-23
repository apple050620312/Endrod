"""Anvil region 檔（.mca）與外部區塊檔（.mcc）的讀取。

伺服器遇到壞掉的區塊會當成不存在並重新產生，等於內容遺失，所以這裡把每一種異常都回報出來。
"""

from __future__ import annotations

import re
import struct
import zlib
from dataclasses import dataclass
from pathlib import Path

from .lz4block import Lz4Error, decompress as lz4_decompress

SECTOR = 4096
EXTERNAL_FLAG = 0x80
REGION_NAME = re.compile(r"r\.(-?\d+)\.(-?\d+)\.mca")
EXTERNAL_NAME = re.compile(r"c\.(-?\d+)\.(-?\d+)\.mcc")


class ChunkError(ValueError):
    """這個區塊的內容讀不出來。"""


@dataclass
class RawChunk:
    x: int
    z: int
    data: bytes | None
    problem: str | None = None
    external: str | None = None


def _inflate(data: bytes, wbits: int) -> bytes:
    stream = zlib.decompressobj(wbits)
    try:
        out = stream.decompress(data) + stream.flush()
    except zlib.error as exc:
        raise ChunkError(f"解壓縮失敗：{exc}") from None
    if not stream.eof:
        raise ChunkError("壓縮資料在結束之前就斷掉了")
    return out


def decompress(kind: int, data: bytes) -> bytes:
    if kind == 1:
        return _inflate(data, 31)
    if kind == 2:
        return _inflate(data, 15)
    if kind == 3:
        return data
    if kind == 4:
        try:
            return lz4_decompress(data)
        except Lz4Error as exc:
            raise ChunkError(str(exc)) from None
    raise ChunkError(f"不認得的壓縮方式 {kind}")


def _read_chunk(blob: bytes, sector: int, count: int, folder: Path, chunk: RawChunk) -> bytes:
    if sector < 2:
        raise ChunkError(f"扇區 {sector} 和檔頭重疊")
    if count == 0:
        raise ChunkError("檔頭寫的扇區數是 0")
    start = sector * SECTOR
    if start + 5 > len(blob):
        raise ChunkError(f"扇區 {sector} 超出檔案結尾")
    length, kind = struct.unpack_from(">iB", blob, start)
    if kind & EXTERNAL_FLAG:
        chunk.external = f"c.{chunk.x}.{chunk.z}.mcc"
        path = folder / chunk.external
        if length != 1:
            raise ChunkError(f"使用外部檔案，但長度是 {length}，不是 1")
        if not path.is_file():
            raise ChunkError(f"找不到外部檔案 {chunk.external}")
        return decompress(kind & ~EXTERNAL_FLAG, path.read_bytes())
    if length <= 0:
        raise ChunkError(f"區塊長度 {length} 不合理")
    # 扇區數最多記到 255，寫滿時以區塊開頭的長度為準。
    if count < 255 and length + 4 > count * SECTOR:
        raise ChunkError(f"區塊長度 {length} 超過檔頭登記的 {count} 個扇區")
    body = blob[start + 5 : start + 4 + length]
    if len(body) != length - 1:
        raise ChunkError(f"區塊被截斷：應有 {length - 1} bytes，只剩 {len(body)}")
    return decompress(kind, body)


def _occupied(blob: bytes, sector: int, count: int) -> range:
    if count == 255 and sector * SECTOR + 4 <= len(blob):
        length = struct.unpack_from(">i", blob, sector * SECTOR)[0]
        count = max(count, -(-(length + 4) // SECTOR))
    return range(sector, sector + count)


def read_region(path: Path) -> tuple[list[RawChunk], list[str]]:
    """回傳檔頭登記的所有區塊，以及屬於整個檔案的問題。"""
    region_x, region_z = map(int, REGION_NAME.fullmatch(path.name).groups())
    blob = path.read_bytes()
    if not blob:
        return [], []
    if len(blob) < 2 * SECTOR:
        return [], [f"檔頭只有 {len(blob)} bytes，應為 {2 * SECTOR}"]
    problems = []
    if len(blob) % SECTOR:
        problems.append(f"檔案大小 {len(blob)} 不是 {SECTOR} 的倍數，沒有正常關閉或被截斷")

    chunks: list[RawChunk] = []
    owner: dict[int, RawChunk] = {}
    for index, entry in enumerate(struct.unpack_from(">1024I", blob)):
        if entry == 0:
            continue
        chunk = RawChunk(region_x * 32 + index % 32, region_z * 32 + index // 32, None)
        chunks.append(chunk)
        sector, count = entry >> 8, entry & 0xFF
        try:
            chunk.data = _read_chunk(blob, sector, count, path.parent, chunk)
        except ChunkError as exc:
            chunk.problem = str(exc)
        clash = {}
        for used in _occupied(blob, sector, count):
            other = owner.setdefault(used, chunk)
            if other is not chunk:
                clash.setdefault((other.x, other.z), used)
        for (x, z), used in clash.items():
            problems.append(f"區塊 ({chunk.x}, {chunk.z}) 和區塊 ({x}, {z}) 都使用扇區 {used}")
    return chunks, problems
