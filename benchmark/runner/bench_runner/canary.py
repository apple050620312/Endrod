"""固定工作量的單執行緒與多執行緒計算，用來看機器本身有沒有變慢。"""

from __future__ import annotations

import hashlib
import threading
import time
from datetime import date
from pathlib import Path
from statistics import median

from .contract import load_json
from .output import write_json

_BLOCK = bytes(1 << 20)


def _hash(megabytes: int) -> None:
    digest = hashlib.sha256()
    for _ in range(megabytes):
        digest.update(_BLOCK)  # 大區塊雜湊會放開 GIL，多執行緒可以真的平行
    digest.digest()


def measure(spec: dict) -> dict:
    started = time.perf_counter()
    _hash(spec["mbSingle"])
    single = time.perf_counter() - started
    threads = [threading.Thread(target=_hash, args=(spec["mbPerThread"],)) for _ in range(spec["threads"])]
    started = time.perf_counter()
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    return {"single": single, "multi": time.perf_counter() - started}


def baseline(path: Path, spec: dict, cpu: str, run=measure, rounds: int = 3) -> dict:
    """讀當日基準；沒有，或機器、工作量不同時，重新量三次取中位數。"""
    key = {"date": date.today().isoformat(), "cpu": cpu, "spec": spec}
    path = Path(path)
    if path.is_file():
        try:
            saved = load_json(path)
            if saved["key"] == key:
                return {"single": saved["single"], "multi": saved["multi"]}
        except (ValueError, KeyError, TypeError):
            pass
    samples = [run(spec) for _ in range(rounds)]
    result = {name: median(s[name] for s in samples) for name in ("single", "multi")}
    write_json(path, {"key": key, **result})
    return result


def drift_pct(base: dict, results) -> float:
    return max(100.0 * abs(r[name] - base[name]) / base[name] for r in results for name in ("single", "multi"))
