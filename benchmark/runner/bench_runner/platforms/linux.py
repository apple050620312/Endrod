"""Linux 實作：程序群組加看門程序、sched_setaffinity、/proc 取樣。"""

from __future__ import annotations

import contextlib
import os
import platform
import signal
import subprocess
import sys
import time
from pathlib import Path

# runner 消失時 stdin 會關閉；沒收到 done 就結束整個程序群組
_WATCHDOG = """
import os, signal, sys
if "done" not in sys.stdin.read():
    try:
        os.killpg(int(sys.argv[1]), signal.SIGKILL)
    except ProcessLookupError:
        pass
"""


def _group_members(pgid: int):
    """回傳群組內每個程序的 /proc/<pid>/stat 欄位（從 state 開始）。"""
    for entry in Path("/proc").iterdir():
        if not entry.name.isdigit():
            continue
        try:
            fields = (entry / "stat").read_text().rpartition(")")[2].split()
        except OSError:
            continue
        if int(fields[2]) == pgid:
            yield fields


def cpu_accuracy_warning() -> str | None:
    # /proc/<pid>/stat 的時間由排程器的精確累計換算，不需要另外用週期計數
    return None


def self_cpu_seconds() -> float:
    return time.process_time()


class ProcessTree:
    def __init__(self, proc: subprocess.Popen, watchdog: subprocess.Popen):
        self.proc = proc
        self._pgid = proc.pid
        self._watchdog = watchdog
        self._closed = False

    def cpu_seconds(self) -> float | None:
        if self._closed:
            return None
        # utime、stime 加上已回收子程序的 cutime、cstime
        ticks = sum(sum(int(v) for v in f[11:15]) for f in _group_members(self._pgid))
        return ticks / os.sysconf("SC_CLK_TCK")

    def active_processes(self) -> int:
        return 0 if self._closed else sum(1 for f in _group_members(self._pgid) if f[0] != "Z")

    def kill(self) -> None:
        if not self._closed:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(self._pgid, signal.SIGKILL)

    def close(self) -> None:
        if self._closed:
            return
        self.kill()
        self._closed = True
        with contextlib.suppress(OSError):
            self._watchdog.communicate(b"done", timeout=5)


def spawn(argv, cwd, env, cpus) -> ProcessTree:
    def prepare():
        if cpus:
            os.sched_setaffinity(0, cpus)

    proc = subprocess.Popen(
        argv,
        cwd=cwd,
        env=env,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        start_new_session=True,
        preexec_fn=prepare,
    )
    try:
        watchdog = subprocess.Popen(
            [sys.executable, "-I", "-c", _WATCHDOG, str(proc.pid)],
            stdin=subprocess.PIPE,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
    except BaseException:
        os.killpg(proc.pid, signal.SIGKILL)
        proc.wait()
        raise
    return ProcessTree(proc, watchdog)


@contextlib.contextmanager
def pinned(cpus):
    before = os.sched_getaffinity(0)
    wanted = set(cpus) & before
    try:
        if wanted:
            os.sched_setaffinity(0, wanted)
        yield
    finally:
        os.sched_setaffinity(0, before)


def topology() -> list[list[int]]:
    allowed = os.sched_getaffinity(0)
    cores: dict = {}
    for cpu in sorted(allowed):
        base = Path(f"/sys/devices/system/cpu/cpu{cpu}/topology")
        try:
            key = (int((base / "physical_package_id").read_text()), int((base / "core_id").read_text()))
        except OSError:
            key = (0, cpu)
        cores.setdefault(key, []).append(cpu)
    return sorted(cores.values())


def _cpu_times() -> tuple[int, int]:
    values = [int(v) for v in Path("/proc/stat").read_text().splitlines()[0].split()[1:9]]
    total = sum(values)
    return total - values[3] - values[4], total


def _keyed(path: str) -> dict:
    values = {}
    for line in Path(path).read_text().splitlines():
        parts = line.split()
        if len(parts) >= 2:
            values[parts[0].rstrip(":")] = int(parts[1])
    return values


def _frequency_pct() -> float | None:
    ratios = []
    for base in Path("/sys/devices/system/cpu").glob("cpu[0-9]*/cpufreq"):
        try:
            current = int((base / "scaling_cur_freq").read_text())
            ratios.append(100.0 * current / int((base / "cpuinfo_max_freq").read_text()))
        except (OSError, ZeroDivisionError):
            continue
    return sum(ratios) / len(ratios) if ratios else None


class Probe:
    def __init__(self):
        self._last = _cpu_times()
        self._percent = 0.0
        self._faults = None

    def sample(self) -> dict:
        busy, total = _cpu_times()
        if total > self._last[1]:
            self._percent = 100.0 * (busy - self._last[0]) / (total - self._last[1])
            self._last = (busy, total)
        memory = _keyed("/proc/meminfo")
        # Linux 沒有 Pages Input/sec，用每秒 major fault 次數代替
        now = os.times().elapsed
        faults = _keyed("/proc/vmstat").get("pgmajfault")
        rate = None
        if faults is not None and self._faults and now > self._faults[0]:
            rate = max(0.0, (faults - self._faults[1]) / (now - self._faults[0]))
        self._faults = None if faults is None else (now, faults)
        return {
            "cpuTotalPct": min(100.0, max(0.0, self._percent)),
            "availableMb": memory["MemAvailable"] / 1024,
            "commitAvailableMb": max(0, memory["CommitLimit"] - memory["Committed_AS"]) / 1024,
            "pagesInputPerSec": rate,
            "cpuPerfPct": _frequency_pct(),
        }

    def close(self) -> None:
        pass


def host_info() -> dict:
    cpu = "unknown"
    for line in Path("/proc/cpuinfo").read_text().splitlines():
        if line.startswith("model name"):
            cpu = line.partition(":")[2].strip()
            break
    try:
        governor = Path("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor").read_text().strip()
    except OSError:
        governor = None
    try:
        name = platform.freedesktop_os_release().get("PRETTY_NAME", "Linux")
    except OSError:
        name = "Linux"
    cores = topology()
    return {
        "cpu": cpu,
        "physicalCores": len(cores),
        "logicalCores": os.cpu_count() or sum(map(len, cores)),
        "ramMb": _keyed("/proc/meminfo")["MemTotal"] // 1024,
        "osName": name,
        "osBuild": platform.release(),
        "powerPlan": governor,
        "defenderExcluded": None,
    }
