"""Windows 實作：Job Object 管理程序樹與 CPU 分配，Win32 API 與 PDH 取樣。"""

from __future__ import annotations

import contextlib
import ctypes
import os
import platform
import subprocess
import threading
import time
import winreg
from ctypes import wintypes
from functools import lru_cache

CREATE_SUSPENDED = 0x00000004
CREATE_NEW_PROCESS_GROUP = 0x00000200

_JOB_LIMIT_AFFINITY = 0x00000010
_JOB_LIMIT_KILL_ON_CLOSE = 0x00002000
_JOB_BASIC_ACCOUNTING = 1
_JOB_PROCESS_ID_LIST = 3
_JOB_EXTENDED_LIMIT = 9

kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
psapi = ctypes.WinDLL("psapi", use_last_error=True)


def _api(dll, name, restype, *argtypes):
    function = getattr(dll, name)
    function.restype = restype
    function.argtypes = list(argtypes)
    return function


HANDLE, DWORD, BOOL = wintypes.HANDLE, wintypes.DWORD, wintypes.BOOL
_CreateJobObject = _api(kernel32, "CreateJobObjectW", HANDLE, ctypes.c_void_p, wintypes.LPCWSTR)
_SetJobInfo = _api(kernel32, "SetInformationJobObject", BOOL, HANDLE, ctypes.c_int, ctypes.c_void_p, DWORD)
_QueryJobInfo = _api(kernel32, "QueryInformationJobObject", BOOL, HANDLE, ctypes.c_int, ctypes.c_void_p, DWORD, ctypes.c_void_p)
_AssignToJob = _api(kernel32, "AssignProcessToJobObject", BOOL, HANDLE, HANDLE)
_TerminateJob = _api(kernel32, "TerminateJobObject", BOOL, HANDLE, wintypes.UINT)
_CloseHandle = _api(kernel32, "CloseHandle", BOOL, HANDLE)
_Snapshot = _api(kernel32, "CreateToolhelp32Snapshot", HANDLE, DWORD, DWORD)
_OpenThread = _api(kernel32, "OpenThread", HANDLE, DWORD, BOOL, DWORD)
_ResumeThread = _api(kernel32, "ResumeThread", DWORD, HANDLE)
_CurrentProcess = _api(kernel32, "GetCurrentProcess", HANDLE)
_GetAffinity = _api(kernel32, "GetProcessAffinityMask", BOOL, HANDLE, ctypes.POINTER(ctypes.c_size_t), ctypes.POINTER(ctypes.c_size_t))
_SetAffinity = _api(kernel32, "SetProcessAffinityMask", BOOL, HANDLE, ctypes.c_size_t)
_SystemTimes = _api(kernel32, "GetSystemTimes", BOOL, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p)
_ProcessorInfo = _api(kernel32, "GetLogicalProcessorInformation", BOOL, ctypes.c_void_p, ctypes.POINTER(DWORD))
_PerformanceInfo = _api(psapi, "GetPerformanceInfo", BOOL, ctypes.c_void_p, DWORD)
_OpenProcess = _api(kernel32, "OpenProcess", HANDLE, DWORD, BOOL, DWORD)

# 程序時間是在計時中斷時記帳的，執行時間短於中斷週期的執行緒常常完全沒被算到，
# 大量短暫喚醒的程序會少算好幾倍。週期計數沒有這個問題。
try:
    _ProcessCycles = _api(kernel32, "QueryProcessCycleTime", BOOL, HANDLE, ctypes.POINTER(ctypes.c_uint64))
    _ThreadCycles = _api(kernel32, "QueryThreadCycleTime", BOOL, HANDLE, ctypes.POINTER(ctypes.c_uint64))
    _IdleCycles = _api(kernel32, "QueryIdleProcessorCycleTime", BOOL, ctypes.POINTER(wintypes.ULONG), ctypes.c_void_p)
    _CurrentThread = _api(kernel32, "GetCurrentThread", HANDLE)
except AttributeError:
    _ProcessCycles = None


class _BasicLimit(ctypes.Structure):
    _fields_ = [
        ("PerProcessUserTimeLimit", ctypes.c_int64),
        ("PerJobUserTimeLimit", ctypes.c_int64),
        ("LimitFlags", DWORD),
        ("MinimumWorkingSetSize", ctypes.c_size_t),
        ("MaximumWorkingSetSize", ctypes.c_size_t),
        ("ActiveProcessLimit", DWORD),
        ("Affinity", ctypes.c_size_t),
        ("PriorityClass", DWORD),
        ("SchedulingClass", DWORD),
    ]


class _ExtendedLimit(ctypes.Structure):
    _fields_ = [
        ("Basic", _BasicLimit),
        ("IoInfo", ctypes.c_uint64 * 6),
        ("ProcessMemoryLimit", ctypes.c_size_t),
        ("JobMemoryLimit", ctypes.c_size_t),
        ("PeakProcessMemoryUsed", ctypes.c_size_t),
        ("PeakJobMemoryUsed", ctypes.c_size_t),
    ]


class _Accounting(ctypes.Structure):
    _fields_ = [
        ("TotalUserTime", ctypes.c_int64),
        ("TotalKernelTime", ctypes.c_int64),
        ("ThisPeriodTotalUserTime", ctypes.c_int64),
        ("ThisPeriodTotalKernelTime", ctypes.c_int64),
        ("TotalPageFaultCount", DWORD),
        ("TotalProcesses", DWORD),
        ("ActiveProcesses", DWORD),
        ("TotalTerminatedProcesses", DWORD),
    ]


class _ThreadEntry(ctypes.Structure):
    _fields_ = [
        ("dwSize", DWORD),
        ("cntUsage", DWORD),
        ("th32ThreadID", DWORD),
        ("th32OwnerProcessID", DWORD),
        ("tpBasePri", wintypes.LONG),
        ("tpDeltaPri", wintypes.LONG),
        ("dwFlags", DWORD),
    ]


def _fail(what: str):
    raise OSError(ctypes.get_last_error(), f"{what} 失敗")


def _spin_rate(trials: int = 40, length: float = 0.004) -> float:
    """忙等一小段時間，量週期計數的頻率。被搶走 CPU 只會讓數值偏低，所以取最大值。"""
    before, after = ctypes.c_uint64(), ctypes.c_uint64()
    thread, best = _CurrentThread(), 0.0
    for _ in range(trials):
        _ThreadCycles(thread, ctypes.byref(before))
        start = time.perf_counter()
        while (now := time.perf_counter()) - start < length:
            pass
        _ThreadCycles(thread, ctypes.byref(after))
        best = max(best, (after.value - before.value) / (now - start))
    return best


@lru_cache(maxsize=None)
def cycle_hz() -> float | None:
    """週期計數的頻率；None 代表沒有週期計數可用。"""
    if _ProcessCycles is None:
        return None
    measured = _spin_rate()
    try:
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, r"HARDWARE\DESCRIPTION\System\CentralProcessor\0") as key:
            booted = winreg.QueryValueEx(key, "~MHz")[0] * 1e6
    except OSError:
        booted = None
    # 開機時校正的值比較穩定；和實測差太多時（計數頻率不是標示時脈）才用實測值
    if booted and (not measured or abs(booted - measured) / booted < 0.05):
        return booted
    return measured or None


def cpu_accuracy_warning() -> str | None:
    if cycle_hz() is None:
        return "這台機器沒有週期計數，CPU 使用量改用程序時間，短暫喚醒的負載會少算"
    return None


def _cycles(handle) -> int:
    value = ctypes.c_uint64()
    return value.value if _ProcessCycles(handle, ctypes.byref(value)) else 0


def self_cpu_seconds() -> float:
    hz = cycle_hz()
    return time.process_time() if hz is None else _cycles(_CurrentProcess()) / hz


class _ProcessIds(ctypes.Structure):
    _fields_ = [("Assigned", DWORD), ("Listed", DWORD), ("Ids", ctypes.c_size_t * 256)]


def _resume(pid: int) -> None:
    snapshot = _Snapshot(0x00000004, 0)
    if snapshot == HANDLE(-1).value:
        _fail("CreateToolhelp32Snapshot")
    entry = _ThreadEntry()
    entry.dwSize = ctypes.sizeof(entry)
    resumed = 0
    try:
        more = kernel32.Thread32First(HANDLE(snapshot), ctypes.byref(entry))
        while more:
            if entry.th32OwnerProcessID == pid:
                thread = _OpenThread(0x0002, False, entry.th32ThreadID)
                if thread:
                    _ResumeThread(thread)
                    _CloseHandle(thread)
                    resumed += 1
            more = kernel32.Thread32Next(HANDLE(snapshot), ctypes.byref(entry))
    finally:
        _CloseHandle(snapshot)
    if not resumed:
        raise OSError("找不到要恢復的執行緒")


class ProcessTree:
    """一個 Job Object。runner 消失時控制代碼跟著關閉，作業系統會結束 job 裡的全部程序。"""

    def __init__(self, job, proc: subprocess.Popen):
        self._job = job
        self.proc = proc
        # 控制代碼留著，程序結束後仍然讀得到它用掉的週期，PID 也不會被重用
        self._handles: dict[int, int] = {}
        self._lock = threading.Lock()

    def _accounting(self) -> _Accounting | None:
        info = _Accounting()
        if self._job and _QueryJobInfo(self._job, _JOB_BASIC_ACCOUNTING, ctypes.byref(info), ctypes.sizeof(info), None):
            return info
        return None

    def _track(self) -> None:
        ids = _ProcessIds()
        # 清單放不下時回傳失敗，但前面的項目仍然有填
        _QueryJobInfo(self._job, _JOB_PROCESS_ID_LIST, ctypes.byref(ids), ctypes.sizeof(ids), None)
        for pid in ids.Ids[: ids.Listed]:
            if pid not in self._handles and (handle := _OpenProcess(0x1000, False, pid)):
                self._handles[pid] = handle

    def time_based_cpu_seconds(self) -> float | None:
        info = self._accounting()
        return None if info is None else (info.TotalUserTime + info.TotalKernelTime) / 1e7

    def cpu_seconds(self) -> float | None:
        hz = cycle_hz()
        if hz is None:
            return self.time_based_cpu_seconds()
        with self._lock:
            if not self._job:
                return None
            self._track()
            return sum(map(_cycles, self._handles.values())) / hz

    def active_processes(self) -> int:
        info = self._accounting()
        return 0 if info is None else info.ActiveProcesses

    def kill(self) -> None:
        if self._job:
            _TerminateJob(self._job, 1)

    def close(self) -> None:
        with self._lock:
            if self._job:
                _TerminateJob(self._job, 1)
                _CloseHandle(self._job)
                self._job = None
            for handle in self._handles.values():
                _CloseHandle(handle)
            self._handles.clear()


def spawn(argv, cwd, env, cpus) -> ProcessTree:
    job = _CreateJobObject(None, None)
    if not job:
        _fail("CreateJobObject")
    proc = None
    try:
        limits = _ExtendedLimit()
        limits.Basic.LimitFlags = _JOB_LIMIT_KILL_ON_CLOSE
        if cpus:
            limits.Basic.LimitFlags |= _JOB_LIMIT_AFFINITY
            limits.Basic.Affinity = sum(1 << c for c in cpus)
        if not _SetJobInfo(job, _JOB_EXTENDED_LIMIT, ctypes.byref(limits), ctypes.sizeof(limits)):
            _fail("SetInformationJobObject")
        # 先暫停再加入 job，避免子程序在加入前就又開了子程序
        proc = subprocess.Popen(
            argv,
            cwd=cwd,
            env=env,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            creationflags=CREATE_SUSPENDED | CREATE_NEW_PROCESS_GROUP,
        )
        if not _AssignToJob(job, int(proc._handle)):
            _fail("AssignProcessToJobObject")
        _resume(proc.pid)
    except BaseException:
        if proc is not None:
            proc.kill()
            proc.wait()
        _CloseHandle(job)
        raise
    return ProcessTree(job, proc)


def _affinity_mask() -> int:
    process, system = ctypes.c_size_t(), ctypes.c_size_t()
    if not _GetAffinity(_CurrentProcess(), ctypes.byref(process), ctypes.byref(system)):
        _fail("GetProcessAffinityMask")
    return process.value


@contextlib.contextmanager
def pinned(cpus):
    before = _affinity_mask()
    wanted = sum(1 << c for c in cpus) & before
    try:
        if wanted:
            _SetAffinity(_CurrentProcess(), wanted)
        yield
    finally:
        _SetAffinity(_CurrentProcess(), before)


class _LogicalInfo(ctypes.Structure):
    _fields_ = [("ProcessorMask", ctypes.c_size_t), ("Relationship", ctypes.c_int), ("Reserved", ctypes.c_uint64 * 2)]


def topology() -> list[list[int]]:
    length = DWORD(0)
    _ProcessorInfo(None, ctypes.byref(length))
    entries = (_LogicalInfo * (length.value // ctypes.sizeof(_LogicalInfo)))()
    if not _ProcessorInfo(entries, ctypes.byref(length)):
        _fail("GetLogicalProcessorInformation")
    allowed = _affinity_mask()
    cores = []
    for entry in entries:
        if entry.Relationship == 0:  # RelationProcessorCore
            cpus = [i for i in range(64) if entry.ProcessorMask & allowed & (1 << i)]
            if cpus:
                cores.append(cpus)
    return sorted(cores)


class _Performance(ctypes.Structure):
    _fields_ = [("cb", DWORD)] + [
        (name, ctypes.c_size_t)
        for name in (
            "CommitTotal", "CommitLimit", "CommitPeak", "PhysicalTotal", "PhysicalAvailable",
            "SystemCache", "KernelTotal", "KernelPaged", "KernelNonpaged", "PageSize",
        )
    ] + [("HandleCount", DWORD), ("ProcessCount", DWORD), ("ThreadCount", DWORD)]


def _performance() -> _Performance:
    info = _Performance()
    info.cb = ctypes.sizeof(info)
    if not _PerformanceInfo(ctypes.byref(info), info.cb):
        _fail("GetPerformanceInfo")
    return info


def _system_times() -> tuple[int, int]:
    idle, kernel, user = ctypes.c_uint64(), ctypes.c_uint64(), ctypes.c_uint64()
    if not _SystemTimes(ctypes.byref(idle), ctypes.byref(kernel), ctypes.byref(user)):
        _fail("GetSystemTimes")
    total = kernel.value + user.value  # kernel 時間已經包含 idle
    return total - idle.value, total


class _CounterValue(ctypes.Structure):
    _fields_ = [("CStatus", DWORD), ("value", ctypes.c_double)]


class _Counters:
    """PDH 計數器。用英文名稱加入，不受系統語言影響。"""

    PATHS = {
        "pagesInputPerSec": r"\Memory\Pages Input/sec",
        "cpuPerfPct": r"\Processor Information(_Total)\% Processor Performance",
    }

    def __init__(self):
        self._query = HANDLE()
        self._counters = {}
        try:
            self._pdh = ctypes.WinDLL("pdh")
            if self._pdh.PdhOpenQueryW(None, 0, ctypes.byref(self._query)):
                return
            for key, path in self.PATHS.items():
                counter = HANDLE()
                if not self._pdh.PdhAddEnglishCounterW(self._query, path, 0, ctypes.byref(counter)):
                    self._counters[key] = counter
            self._pdh.PdhCollectQueryData(self._query)
        except OSError:
            self._counters = {}

    def read(self) -> dict:
        values = dict.fromkeys(self.PATHS)
        if not self._counters or self._pdh.PdhCollectQueryData(self._query):
            return values
        for key, counter in self._counters.items():
            out = _CounterValue()
            # PDH_FMT_DOUBLE | PDH_FMT_NOCAP100
            if not self._pdh.PdhGetFormattedCounterValue(counter, 0x8200, None, ctypes.byref(out)) and out.CStatus in (0, 1):
                values[key] = max(0.0, out.value)
        return values

    def close(self) -> None:
        if self._query:
            self._pdh.PdhCloseQuery(self._query)
            self._query = HANDLE()


def _idle_cycles() -> tuple[float, int, int]:
    """(時間, 目前處理器群組所有邏輯處理器的 idle 週期總和, 處理器數)。"""
    values = (ctypes.c_uint64 * 64)()
    length = wintypes.ULONG(ctypes.sizeof(values))
    if not _IdleCycles(ctypes.byref(length), values):
        _fail("QueryIdleProcessorCycleTime")
    count = length.value // ctypes.sizeof(ctypes.c_uint64)
    return time.perf_counter(), sum(values[:count]), count


class Probe:
    def __init__(self):
        # 整機使用率要和各程序用同一種來源，「其他程序 = 整機 − 自己」才算得對
        self._hz = cycle_hz()
        self._last = _system_times() if self._hz is None else _idle_cycles()
        self._percent = 0.0
        self._counters = _Counters()

    def _cpu_percent(self) -> float:
        if self._hz is None:
            busy, total = _system_times()
            if total > self._last[1]:
                self._percent = 100.0 * (busy - self._last[0]) / (total - self._last[1])
                self._last = (busy, total)
        else:
            now, idle, count = _idle_cycles()
            if now > self._last[0]:
                available = (now - self._last[0]) * self._hz * count
                self._percent = 100.0 * (1.0 - (idle - self._last[1]) / available)
                self._last = (now, idle, count)
        return min(100.0, max(0.0, self._percent))

    def sample(self) -> dict:
        info = _performance()
        megabyte = 1024 * 1024
        return {
            "cpuTotalPct": self._cpu_percent(),
            "availableMb": info.PhysicalAvailable * info.PageSize / megabyte,
            "commitAvailableMb": max(0, info.CommitLimit - info.CommitTotal) * info.PageSize / megabyte,
            **self._counters.read(),
        }

    def close(self) -> None:
        self._counters.close()


def _registry(path: str, name: str) -> str | None:
    try:
        with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE, path) as key:
            return str(winreg.QueryValueEx(key, name)[0]).strip()
    except OSError:
        return None


_POWER_PLANS = {
    "381b4222-f694-41f0-9685-ff5bb260df2e": "balanced",
    "8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c": "high-performance",
    "a1841308-3541-4fab-bc81-f71556f20b4a": "power-saver",
    "e9a42b02-d5df-448d-aa00-03f14749eb61": "ultimate-performance",
}


def _power_plan() -> str | None:
    try:
        output = subprocess.run(["powercfg", "/getactivescheme"], capture_output=True, timeout=10).stdout
    except (OSError, subprocess.TimeoutExpired):
        return None
    text = output.decode("ascii", "replace").lower()
    for guid, name in _POWER_PLANS.items():
        if guid in text:
            return name
    return "custom" if text.strip() else None


def host_info() -> dict:
    info = _performance()
    cpu = _registry(r"HARDWARE\DESCRIPTION\System\CentralProcessor\0", "ProcessorNameString")
    name = _registry(r"SOFTWARE\Microsoft\Windows NT\CurrentVersion", "ProductName")
    cores = topology()
    return {
        "cpu": cpu or platform.processor() or "unknown",
        "physicalCores": len(cores),
        "logicalCores": os.cpu_count() or sum(map(len, cores)),
        "ramMb": int(info.PhysicalTotal * info.PageSize / (1024 * 1024)),
        "osName": name or f"Windows {platform.release()}",
        "osBuild": platform.version() or "unknown",
        "powerPlan": _power_plan(),
        # 查詢排除清單需要系統管理員權限，不猜
        "defenderExcluded": None,
    }
