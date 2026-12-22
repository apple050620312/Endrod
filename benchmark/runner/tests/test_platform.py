"""作業系統相依的部分：CPU 計量、CPU 分配、程序樹，以及 runner 被強制結束。"""

import os
import signal
import subprocess
import sys
import time
import unittest

from helpers import PYTHON, TESTS, Sandbox
from bench_runner import platforms

PLATFORM = platforms.load()

# 每毫秒左右忙一下再睡。實際用量＝次數 × 單次忙碌時間的中位數，中位數不受被搶走的那幾次影響
BURSTS = """
import sys, time
spent = []
end = time.perf_counter() + 1.0
while time.perf_counter() < end:
    start = time.perf_counter()
    while time.perf_counter() - start < 0.0002:
        pass
    spent.append(time.perf_counter() - start)
    time.sleep(0.001)
spent.sort()
print(len(spent) * spent[len(spent) // 2], flush=True)
sys.stdin.readline()
"""


def spawn(code, cpus=None):
    return PLATFORM.spawn([PYTHON, "-S", "-c", code], None, dict(os.environ), cpus)


class Watched:
    """用 PID 盯住一個程序。先拿到控制代碼，PID 被重用也不會認錯。"""

    def __init__(self, pid):
        self.pid = pid
        self.handle = None
        if os.name == "nt":
            import ctypes

            kernel32 = ctypes.WinDLL("kernel32")
            kernel32.OpenProcess.restype = ctypes.c_void_p
            self.kernel32 = kernel32
            self.handle = ctypes.c_void_p(kernel32.OpenProcess(0x00100000, False, pid))

    def alive(self):
        if os.name == "nt":
            return bool(self.handle.value) and self.kernel32.WaitForSingleObject(self.handle, 0) == 0x102
        try:
            with open(f"/proc/{self.pid}/stat") as handle:
                return handle.read().rpartition(")")[2].split()[0] != "Z"
        except OSError:
            return False

    def gone_within(self, seconds):
        deadline = time.monotonic() + seconds
        while self.alive() and time.monotonic() < deadline:
            time.sleep(0.02)
        return not self.alive()

    def close(self):
        if self.handle and self.handle.value:
            self.kernel32.CloseHandle(self.handle)


class CpuTimeTest(unittest.TestCase):
    @unittest.skipUnless(os.name == "nt" and PLATFORM.cpu_accuracy_warning() is None, "只適用有週期計數的 Windows")
    def test_cycle_count_sees_short_bursts(self):
        tree = spawn(BURSTS)
        self.addCleanup(tree.close)
        tree.cpu_seconds()  # 程序還在時先記住它
        actual = float(tree.proc.stdout.readline())
        cycles, ticks = tree.cpu_seconds(), tree.time_based_cpu_seconds()
        report = f"實際約 {actual:.3f} 秒，週期計數 {cycles:.3f} 秒，程序時間 {ticks:.3f} 秒"
        # 喚醒本身也花時間，所以週期計數會比忙等的部分多一些
        self.assertGreater(cycles, actual * 0.8, report)
        self.assertLess(cycles, actual * 2.0, report)
        print(f"\n{report}", file=sys.stderr)
        # 程序結束後仍然讀得到
        tree.proc.communicate(b"\n", timeout=10)
        self.assertGreaterEqual(tree.cpu_seconds(), cycles)

    def test_runner_itself_uses_the_same_source(self):
        before = PLATFORM.self_cpu_seconds()
        deadline = time.perf_counter() + 0.1
        while time.perf_counter() < deadline:
            pass
        used = PLATFORM.self_cpu_seconds() - before
        self.assertGreater(used, 0.02)
        self.assertLess(used, 0.5)

    def test_system_sample(self):
        probe = PLATFORM.Probe()
        self.addCleanup(probe.close)
        time.sleep(0.2)
        sample = probe.sample()
        self.assertTrue(0 <= sample["cpuTotalPct"] <= 100)
        self.assertGreater(sample["availableMb"], 0)
        self.assertEqual(
            sorted(sample), ["availableMb", "commitAvailableMb", "cpuPerfPct", "cpuTotalPct", "pagesInputPerSec"]
        )

    def test_host(self):
        host = PLATFORM.host_info()
        self.assertGreaterEqual(host["logicalCores"], host["physicalCores"])
        self.assertGreater(host["ramMb"], 0)


class ProcessTreeTest(unittest.TestCase):
    def test_affinity_applies_to_the_child(self):
        cpus = PLATFORM.topology()[0]
        if os.name == "nt":
            code = (
                "import ctypes; k = ctypes.WinDLL('kernel32'); k.GetCurrentProcess.restype = ctypes.c_void_p;"
                "a, b = ctypes.c_size_t(), ctypes.c_size_t();"
                "k.GetProcessAffinityMask(ctypes.c_void_p(k.GetCurrentProcess()), ctypes.byref(a), ctypes.byref(b));"
                "print(a.value)"
            )
        else:
            code = "import os; print(sum(1 << c for c in os.sched_getaffinity(0)))"
        tree = spawn(code, cpus)
        self.addCleanup(tree.close)
        self.assertEqual(int(tree.proc.communicate(timeout=10)[0]), sum(1 << c for c in cpus))

    def test_closing_ends_grandchildren(self):
        tree = spawn(
            "import subprocess, sys, time;"
            "p = subprocess.Popen([sys.executable, '-S', '-c', 'import time; time.sleep(30)']);"
            "print(p.pid, flush=True); time.sleep(30)"
        )
        self.addCleanup(tree.close)
        grandchild = Watched(int(tree.proc.stdout.readline()))
        self.addCleanup(grandchild.close)
        self.assertTrue(grandchild.alive())
        tree.close()
        self.assertTrue(grandchild.gone_within(5))
        tree.proc.communicate(timeout=10)


class KilledRunnerTest(unittest.TestCase):
    def test_children_die_with_the_runner(self):
        box = Sandbox()
        self.addCleanup(box.cleanup)
        box.make_worlds()
        path = box.write_config(server_faults=["spawn-child"], loadgen_faults=["hang@loadgen.join"])
        runner = subprocess.Popen(
            [sys.executable, str(TESTS / "drive.py"), str(path), str(box.root), str(box.port)],
            stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
        )
        self.addCleanup(runner.kill)
        names = ("runner", "server", "grandchild", "loadgen")
        files = [box.pids / f"{n}.pid" for n in names]
        deadline = time.monotonic() + 20
        while not all(f.exists() for f in files):
            if runner.poll() is not None:
                self.fail(runner.stderr.read().decode("utf-8", "replace"))
            self.assertLess(time.monotonic(), deadline, "程序沒有全部啟動")
            time.sleep(0.02)
        watched = [Watched(int(f.read_text())) for f in files]
        for one in watched:
            self.addCleanup(one.close)
        self.assertTrue(all(w.alive() for w in watched))
        # Windows 上是 TerminateProcess，Linux 上用 SIGKILL：runner 沒有機會收尾
        os.kill(watched[0].pid, getattr(signal, "SIGKILL", signal.SIGTERM))
        for name, one in zip(names, watched):
            self.assertTrue(one.gone_within(10), f"{name} 還活著")
        runner.communicate(timeout=10)


if __name__ == "__main__":
    unittest.main()
