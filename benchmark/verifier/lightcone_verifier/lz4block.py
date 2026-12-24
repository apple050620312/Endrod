"""lz4-java 的 LZ4Block 串流。Minecraft 設定為 lz4 時使用，和標準的 LZ4 frame 格式不同。"""

from __future__ import annotations

import struct

_HEADER = struct.Struct("<8sBiiI")
_SEED = 0x9747B28C
_P1, _P2, _P3, _P4, _P5 = 2654435761, 2246822519, 3266489917, 668265263, 374761393
_MASK = 0xFFFFFFFF


class Lz4Error(ValueError):
    pass


def xxh32(data: bytes) -> int:
    seed, size, pos = _SEED, len(data), 0
    if size >= 16:
        a, b, c, d = (seed + _P1 + _P2) & _MASK, (seed + _P2) & _MASK, seed, (seed - _P1) & _MASK
        for w, x, y, z in struct.iter_unpack("<4I", data[: size - size % 16]):
            a = (a + w * _P2) & _MASK
            a = ((a << 13 | a >> 19) * _P1) & _MASK
            b = (b + x * _P2) & _MASK
            b = ((b << 13 | b >> 19) * _P1) & _MASK
            c = (c + y * _P2) & _MASK
            c = ((c << 13 | c >> 19) * _P1) & _MASK
            d = (d + z * _P2) & _MASK
            d = ((d << 13 | d >> 19) * _P1) & _MASK
        value = (a << 1 | a >> 31) + (b << 7 | b >> 25) + (c << 12 | c >> 20) + (d << 18 | d >> 14)
        pos = size - size % 16
    else:
        value = seed + _P5
    value = (value + size) & _MASK
    while pos + 4 <= size:
        value = (value + int.from_bytes(data[pos : pos + 4], "little") * _P3) & _MASK
        value = ((value << 17 | value >> 15) * _P4) & _MASK
        pos += 4
    for byte in data[pos:]:
        value = (value + byte * _P5) & _MASK
        value = ((value << 11 | value >> 21) * _P1) & _MASK
    value = ((value ^ value >> 15) * _P2) & _MASK
    value = ((value ^ value >> 13) * _P3) & _MASK
    return value ^ value >> 16


def _decompress_block(src: bytes, expected: int) -> bytes:
    out, pos, end = bytearray(), 0, len(src)
    try:
        while True:
            token = src[pos]
            pos += 1
            literals = token >> 4
            if literals == 15:
                while (extra := src[pos]) == 255:
                    literals += 255
                    pos += 1
                literals += extra
                pos += 1
            if pos + literals > end:
                raise Lz4Error("LZ4 區塊的 literal 超出範圍")
            out += src[pos : pos + literals]
            pos += literals
            if pos == end:
                break
            offset = src[pos] | src[pos + 1] << 8
            pos += 2
            length = (token & 15) + 4
            if length == 19:
                while (extra := src[pos]) == 255:
                    length += 255
                    pos += 1
                length += extra
                pos += 1
            start = len(out) - offset
            if offset == 0 or start < 0 or len(out) + length > expected:
                raise Lz4Error("LZ4 區塊的回溯位置或長度不合理")
            if offset >= length:
                out += out[start : start + length]
            else:
                out += (bytes(out[start:]) * (length // offset + 1))[:length]
    except IndexError:
        raise Lz4Error("LZ4 區塊被截斷") from None
    if len(out) != expected:
        raise Lz4Error(f"LZ4 區塊解壓縮後是 {len(out)} bytes，應為 {expected}")
    return bytes(out)


def decompress(data: bytes) -> bytes:
    out, pos = [], 0
    while True:
        if pos + _HEADER.size > len(data):
            raise Lz4Error("LZ4 串流沒有結束標記，可能被截斷")
        magic, token, packed, size, check = _HEADER.unpack_from(data, pos)
        pos += _HEADER.size
        method = token & 0xF0
        if magic != b"LZ4Block" or method not in (0x10, 0x20) or packed < 0 or not 0 <= size <= 1 << 10 + (token & 15):
            raise Lz4Error("LZ4 區塊標頭錯誤")
        if (size == 0) != (packed == 0) or (method == 0x10 and packed != size):
            raise Lz4Error("LZ4 區塊標頭的長度互相矛盾")
        if size == 0:
            if check:
                raise Lz4Error("LZ4 結束標記的檢查碼錯誤")
            return b"".join(out)
        body = data[pos : pos + packed]
        if len(body) != packed:
            raise Lz4Error("LZ4 區塊被截斷")
        pos += packed
        block = body if method == 0x10 else _decompress_block(body, size)
        # lz4-java 只保留檢查碼的低 28 位元。
        if xxh32(block) & 0x0FFFFFFF != check:
            raise Lz4Error("LZ4 區塊的檢查碼不符")
        out.append(block)
