"""系統取樣與環境有效性（METRICS.md 第 7 節）。"""

from __future__ import annotations

import math
import threading
import time
from statistics import median

LIMITS = {
    "backgroundCpuMedianPct": (10, "max", "background_cpu"),
    "backgroundCpuP95Pct": (25, "max", "background_cpu"),
    "canaryDriftPct": (5, "max", "canary_drift"),
    "availableMemoryMinMb": (1536, "min", "low_memory"),
    "hardFaultSeconds": (10, "max", "hard_faults"),
    "cpuFrequencyDriftPct": (5, "max", "cpu_frequency_drift"),
    "loadgenMinMovesPerSec": (19.5, "min", "loadgen_rate"),
    "clientDisconnects": (0, "max", "bot_disconnect_client"),
}


def check(name: str, value, limit=None) -> dict:
    default, direction, _ = LIMITS[name]
    limit = default if limit is None else limit
    if value is None:
        return {"value": None, "limit": limit, "pass": None}
    value = round(value, 3)
    return {"value": value, "limit": limit, "pass": value <= limit if direction == "max" else value >= limit}


def failed_reasons(checks: dict) -> list[str]:
    return list(dict.fromkeys(LIMITS[name][2] for name, c in checks.items() if c["pass"] is False))


def nearest_rank(values, fraction: float) -> float:
    ordered = sorted(values)
    return ordered[max(1, math.ceil(fraction * len(ordered))) - 1]


def background_cpu(line: dict, logical_cores: int) -> float | None:
    used = (line["serverCpuCores"], line["loadgenCpuCores"], line["harnessCpuCores"])
    if any(v is None for v in used):
        return None
    return max(0.0, line["cpuTotalPct"] - 100.0 * sum(used) / logical_cores)


def _longest_fault_seconds(window) -> float:
    longest, start = 0.0, None
    for line in window:
        rate = line["pagesInputPerSec"]
        if rate is not None and rate > 500:
            start = line["t"] if start is None else start
            # 一筆樣本代表一秒
            longest = max(longest, (line["t"] - start) / 1000 + 1)
        else:
            start = None
    return longest


def _frequency_drift(samples) -> float | None:
    points = [(s["t"], s["cpuPerfPct"]) for s in samples if s["cpuPerfPct"] is not None]
    # 量測樣本不到 60 秒時，前後兩段 30 秒會重疊，比較沒有意義
    if len(points) < 2 or len(samples) < 60:
        return None
    head = [v for _, v in points[:30]]
    tail = [v for _, v in points[-30:]]
    first, last = sum(head) / len(head), sum(tail) / len(tail)
    return 100.0 * abs(last - first) / first if first else None


def evaluate(samples, windows, logical_cores, moves, disconnects, canary_drift) -> dict:
    """samples 是 os.ndjson 的行；windows 是每個量測時段的 (起, 迄)。"""
    per_window = [[s for s in samples if start <= s["t"] < end] for start, end in windows]
    inside = [s for window in per_window for s in window]
    background = [v for v in (background_cpu(s, logical_cores) for s in inside) if v is not None]
    faults = [_longest_fault_seconds(w) for w in per_window if any(s["pagesInputPerSec"] is not None for s in w)]
    values = {
        "backgroundCpuMedianPct": median(background) if background else None,
        "backgroundCpuP95Pct": nearest_rank(background, 0.95) if background else None,
        "canaryDriftPct": canary_drift,
        "availableMemoryMinMb": min((s["availableMb"] for s in inside), default=None),
        "hardFaultSeconds": max(faults) if faults else None,
        "cpuFrequencyDriftPct": _frequency_drift(inside),
        "loadgenMinMovesPerSec": min(moves) if moves else None,
        "clientDisconnects": disconnects,
    }
    return {name: check(name, value) for name, value in values.items()}


class Sampler:
    """每秒（以 t 計）寫一行 os.ndjson，獨立執行緒。"""

    def __init__(self, probe, clock, writer, server, loadgen, harness=time.process_time):
        """server、loadgen 回傳目前子程序（或 None），harness 回傳 runner 自己的 CPU 秒數。"""
        self.probe = probe
        self.clock = clock
        self.writer = writer
        self.sources = {"serverCpuCores": server, "loadgenCpuCores": loadgen}
        self.harness = harness
        self.samples: list[dict] = []
        self.error: str | None = None
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._loop, daemon=True)

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread.ident:
            self._thread.join(15)

    def _cpu(self) -> dict:
        readings = {}
        for name, getter in self.sources.items():
            child = getter()
            readings[name] = None if child is None else child.cpu_seconds()
        readings["harnessCpuCores"] = self.harness()
        return readings

    def _loop(self) -> None:
        try:
            previous, at = self._cpu(), time.perf_counter()
            interval = self.clock.real_seconds(1000)
            target = at + interval
            while not self._stop.wait(max(0.0, target - time.perf_counter())):
                target = max(target + interval, time.perf_counter())
                current, now = self._cpu(), time.perf_counter()
                elapsed = max(now - at, 1e-6)
                cores = {
                    name: None
                    if current[name] is None or previous[name] is None
                    else round(max(0.0, current[name] - previous[name]) / elapsed, 3)
                    for name in current
                }
                previous, at = current, now
                system = self.probe.sample()
                line = {
                    "t": self.clock.now(),
                    "cpuTotalPct": round(system["cpuTotalPct"], 2),
                    "serverCpuCores": cores["serverCpuCores"],
                    "loadgenCpuCores": cores["loadgenCpuCores"],
                    "harnessCpuCores": cores["harnessCpuCores"] or 0.0,
                    **{
                        key: None if system[key] is None else round(system[key], 2)
                        for key in ("availableMb", "commitAvailableMb", "pagesInputPerSec", "cpuPerfPct")
                    },
                }
                self.samples.append(line)
                self.writer.write(line)
        except Exception as error:  # 取樣失敗不能讓 runner 當掉，由主流程回報
            self.error = f"{type(error).__name__}: {error}"
