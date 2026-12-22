"""契約裡的 t：相對於 t0UnixMs 的毫秒數。啟動時對一次系統時鐘，之後只用單調時鐘。"""

from __future__ import annotations

import time
from datetime import datetime, timezone


class Clock:
    # speed 只給測試用：t 走得比實際時間快，逾時與量測窗口就跟著縮短
    def __init__(self, speed: float = 1.0):
        self.speed = speed
        self.t0_unix_ms = time.time_ns() // 1_000_000
        self._origin = time.perf_counter()

    def now(self) -> int:
        return int((time.perf_counter() - self._origin) * 1000 * self.speed)

    def real_seconds(self, t_ms: float) -> float:
        return t_ms / 1000 / self.speed

    def utc(self) -> str:
        moment = datetime.fromtimestamp(self.t0_unix_ms // 1000, tz=timezone.utc)
        return f"{moment:%Y-%m-%dT%H:%M:%S}.{self.t0_unix_ms % 1000:03d}Z"
