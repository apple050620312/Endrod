"""寫檔：本機路徑代換、原子寫入、NDJSON、雜湊。"""

from __future__ import annotations

import hashlib
import json
import os
import re
import threading
import time
from pathlib import Path

_GENERIC_HOME = (
    re.compile(r"[A-Za-z]:(?:\\+|/+)[Uu]sers(?:\\+|/+)[^\\/\s\"';:,]+"),
    re.compile(r"/(?:home|Users)/[^/\\\s\"';:,]+"),
)


def _path_pattern(path: str) -> re.Pattern:
    """同一個路徑不論用斜線、反斜線或 JSON 的雙反斜線寫法都要認得。"""
    parts = [re.escape(p) for p in re.split(r"[\\/]+", path.rstrip("\\/"))]
    flags = re.IGNORECASE if os.name == "nt" else 0
    return re.compile(r"(?:\\+|/+)".join(parts) + r"(?![\w.-])", flags)


class Sanitizer:
    def __init__(self, run_dir: Path | None = None, home: Path | None = None):
        self._rules: list[tuple[re.Pattern, str]] = []
        if run_dir is not None:
            self._rules.append((_path_pattern(str(Path(run_dir).resolve())), "<RUN_DIR>"))
        home = Path.home() if home is None else home
        # 家目錄是磁碟根目錄時不能整個取代
        if len(Path(home).parts) > 1:
            self._rules.append((_path_pattern(str(home)), "<HOME>"))
        self._rules += [(p, "<HOME>") for p in _GENERIC_HOME]

    def text(self, value: str) -> str:
        for pattern, code in self._rules:
            value = pattern.sub(code, value)
        return value

    def value(self, obj):
        if isinstance(obj, str):
            return self.text(obj)
        if isinstance(obj, dict):
            return {k: self.value(v) for k, v in obj.items()}
        if isinstance(obj, (list, tuple)):
            return [self.value(v) for v in obj]
        return obj


def _replace(source: Path, target: Path) -> None:
    # Windows 上目標檔被別人開著時 rename 會暫時失敗
    for attempt in range(20):
        try:
            os.replace(source, target)
            return
        except PermissionError:
            if attempt == 19:
                raise
            time.sleep(0.05)


def write_json(path: Path, document, sanitizer: Sanitizer | None = None) -> None:
    path = Path(path)
    if sanitizer:
        document = sanitizer.value(document)
    temp = path.with_name(path.name + ".tmp")
    text = json.dumps(document, ensure_ascii=False, indent=2, allow_nan=False) + "\n"
    temp.write_bytes(text.encode("utf-8"))
    _replace(temp, path)


class NdjsonWriter:
    def __init__(self, path: Path, sanitizer: Sanitizer | None = None):
        self._file = open(path, "wb")
        self._sanitizer = sanitizer
        self._lock = threading.Lock()

    def write(self, document: dict) -> None:
        if self._sanitizer:
            document = self._sanitizer.value(document)
        line = json.dumps(document, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        with self._lock:
            if not self._file.closed:
                self._file.write(line.encode("utf-8") + b"\n")
                self._file.flush()

    def close(self) -> None:
        with self._lock:
            self._file.close()


class TextLog:
    def __init__(self, path: Path, sanitizer: Sanitizer | None = None):
        self._file = open(path, "ab")
        self._sanitizer = sanitizer
        self._lock = threading.Lock()

    def write(self, line: str) -> None:
        if self._sanitizer:
            line = self._sanitizer.text(line)
        with self._lock:
            if not self._file.closed:
                self._file.write(line.encode("utf-8", "replace") + b"\n")
                self._file.flush()

    def close(self) -> None:
        with self._lock:
            self._file.close()


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while block := handle.read(1 << 20):
            digest.update(block)
    return digest.hexdigest()


def sha256_tree(root: Path) -> str:
    """資料夾雜湊：依相對路徑排序後，逐一加入路徑與檔案雜湊。"""
    root = Path(root)
    digest = hashlib.sha256()
    files = sorted((p.relative_to(root).as_posix(), p) for p in root.rglob("*") if p.is_file())
    for relative, path in files:
        digest.update(f"{relative}\0{sha256_file(path)}\n".encode("utf-8"))
    return digest.hexdigest()


def sha256_json(document) -> str:
    text = json.dumps(document, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()
