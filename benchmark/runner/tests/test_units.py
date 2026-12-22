"""有效性計算、路徑代換、log 判讀、CPU 分配與排程。"""

import unittest
from datetime import datetime, timezone
from pathlib import Path

from helpers import Sandbox, compare, config, contract_checks
from bench_runner import canary, envcheck
from bench_runner.guard import SetupError
from bench_runner.output import Sanitizer
from bench_runner.runflow import is_stable, recorded_arguments
from bench_runner.session import ExceptionDetector


def os_line(t, total=30.0, server=4.0, loadgen=0.5, harness=0.1, available=8000.0, faults=0.0, perf=100.0):
    return {
        "t": t, "cpuTotalPct": total, "serverCpuCores": server, "loadgenCpuCores": loadgen,
        "harnessCpuCores": harness, "availableMb": available, "commitAvailableMb": 9000.0,
        "pagesInputPerSec": faults, "cpuPerfPct": perf,
    }


class EnvironmentCheckTest(unittest.TestCase):
    def evaluate(self, samples, windows=((0, 100_000),), moves=(20.0,), disconnects=0, drift=1.0):
        return envcheck.evaluate(samples, list(windows), 16, list(moves), disconnects, drift)

    def test_background_cpu_subtracts_our_own_processes(self):
        # 30% − (4 + 0.5 + 0.1) ÷ 16 = 1.25%
        checks = self.evaluate([os_line(i * 1000) for i in range(10)])
        self.assertEqual(checks["backgroundCpuMedianPct"]["value"], 1.25)
        self.assertEqual(envcheck.failed_reasons(checks), [])
        checks = self.evaluate([os_line(0, total=10.0), os_line(1000, total=60.0, server=None)])
        self.assertEqual(checks["backgroundCpuP95Pct"]["value"], 0.0)

    def test_p95_uses_nearest_rank(self):
        self.assertEqual(envcheck.nearest_rank(range(1, 21), 0.95), 19)
        self.assertEqual(envcheck.nearest_rank([7], 0.95), 7)

    def test_only_samples_inside_windows_count(self):
        samples = [os_line(0, available=100.0), os_line(5000), os_line(10_000, available=100.0)]
        checks = self.evaluate(samples, windows=((1000, 10_000),))
        self.assertEqual(checks["availableMemoryMinMb"]["value"], 8000.0)

    def test_hard_faults_need_a_continuous_run(self):
        samples = [os_line(i * 1000, faults=900.0 if i != 6 else 0.0) for i in range(12)]
        self.assertEqual(self.evaluate(samples)["hardFaultSeconds"]["value"], 6.0)
        samples = [os_line(i * 1000, faults=900.0) for i in range(12)]
        self.assertFalse(self.evaluate(samples)["hardFaultSeconds"]["pass"])

    def test_frequency_drift(self):
        samples = [os_line(i * 1000, perf=100.0 if i < 45 else 90.0) for i in range(90)]
        self.assertEqual(self.evaluate(samples)["cpuFrequencyDriftPct"]["value"], 10.0)
        self.assertIsNone(self.evaluate(samples[:40])["cpuFrequencyDriftPct"]["value"])

    def test_nothing_measured(self):
        checks = self.evaluate([], windows=(), moves=(), disconnects=None, drift=None)
        for name, result in checks.items():
            self.assertEqual((result["value"], result["pass"]), (None, None), name)

    def test_stability_rule(self):
        def sample(regions=2, chunks=1000, mspt=10.0):
            return {"regionCount": regions, "chunks": chunks, "msptMedianMax": mspt}

        self.assertTrue(is_stable([sample(), sample(chunks=1009), sample(mspt=10.9)]))
        self.assertTrue(is_stable([sample(mspt=100), sample(mspt=104), sample(mspt=105)]))
        self.assertFalse(is_stable([sample(), sample()]))
        self.assertFalse(is_stable([sample(), sample(), sample(regions=3)]))
        self.assertFalse(is_stable([sample(), sample(), sample(chunks=1020)]))
        self.assertFalse(is_stable([sample(), sample(), sample(mspt=11.5)]))
        self.assertFalse(is_stable([sample(), sample(), sample(mspt=None)]))

    def test_canary_baseline_is_reused_within_a_day(self):
        box = Sandbox()
        self.addCleanup(box.cleanup)
        calls = []

        def run(spec):
            calls.append(spec)
            return {"single": float(len(calls)), "multi": 2.0}

        path, spec = box.root / "baseline.json", {"mbSingle": 1, "threads": 2, "mbPerThread": 1}
        first = canary.baseline(path, spec, "cpu", run)
        self.assertEqual((first["single"], len(calls)), (2.0, 3))
        self.assertEqual(canary.baseline(path, spec, "cpu", run), first)
        canary.baseline(path, spec, "another cpu", run)
        self.assertEqual(len(calls), 6)
        self.assertGreater(canary.measure(spec)["multi"], 0)
        self.assertAlmostEqual(canary.drift_pct({"single": 2, "multi": 2}, [{"single": 2.2, "multi": 1.8}]), 10.0)


class TextTest(unittest.TestCase):
    def test_local_paths_are_replaced(self):
        home = Path(r"C:\Users\Someone Name") if Path("C:/").exists() else Path("/home/someone")
        run = home / "bench" / "runs" / "001"
        sanitizer = Sanitizer(run, home)
        for form in (str(run), str(run).replace("\\", "/"), str(run).replace("\\", "\\\\")):
            self.assertEqual(sanitizer.text(f"x={form}/gc.log"), "x=<RUN_DIR>/gc.log")
        self.assertEqual(sanitizer.value({"a": [str(home / "x")]})["a"][0].replace("\\", "/"), "<HOME>/x")
        self.assertEqual(sanitizer.text(r"D:\Users\other\a.txt"), r"<HOME>\a.txt")
        self.assertEqual(sanitizer.text("/home/other/a"), "<HOME>/a")

    def test_recorded_jvm_arguments_have_no_other_paths(self):
        sanitizer = Sanitizer(Path("D:/out/run1"), Path("C:/Users/me"))
        recorded = recorded_arguments(sanitizer, [
            "-javaagent:E:\\tools\\agent.jar=x", '-Xlog:gc:file="D:\\out\\run1\\gc.log":time',
            "-Dcache=/srv/data/cache", "-Xmx4G",
        ])
        self.assertEqual(recorded[0], "-javaagent:agent.jar=x")
        self.assertEqual(recorded[1].replace("\\", "/"), '-Xlog:gc:file="<RUN_DIR>/gc.log":time')
        self.assertEqual(recorded[2:], ["-Dcache=cache", "-Xmx4G"])


class ExceptionLogTest(unittest.TestCase):
    FRAME = "\tat net.example.Thing.run(Thing.java:1) ~[server.jar:?]"

    def count(self, *lines):
        detector = ExceptionDetector()
        return sum(detector.feed(line) is not None for line in lines)

    def test_error_with_stack_trace(self):
        self.assertEqual(
            self.count("[10:00:00 ERROR]: Could not tick", "java.lang.NullPointerException: x", self.FRAME, self.FRAME),
            1,
        )
        self.assertEqual(self.count("[10:00:00] [Region Scheduler Thread #0/FATAL]: boom", "java.lang.Error", self.FRAME), 1)

    def test_every_line_carries_a_header(self):
        self.assertEqual(self.count(
            "[10:00:00 ERROR]: java.lang.IllegalStateException: x", f"[10:00:00 ERROR]: {self.FRAME}",
        ), 1)

    def test_not_counted(self):
        self.assertEqual(self.count("[10:00:00 ERROR]: no trace here", "[10:00:01 INFO]: ok", self.FRAME), 0)
        self.assertEqual(self.count("[10:00:00 WARN]: slow", "java.lang.Exception", self.FRAME), 0)
        self.assertEqual(self.count("[10:00:00 ERROR]: [bench-scenario] failed", "java.lang.Error", self.FRAME), 0)
        self.assertEqual(self.count(
            "[10:00:00 ERROR]: [bench-metrics] failed", "[10:00:00 ERROR]: java.lang.Error: x",
            f"[10:00:00 ERROR]: {self.FRAME}",
        ), 0)


class AllocationTest(unittest.TestCase):
    CORES = [[i * 2, i * 2 + 1] for i in range(8)]

    def test_last_two_cores_go_to_loadgen(self):
        cpus = compare.allocate(self.CORES)
        self.assertEqual(cpus["server"], list(range(12)))
        self.assertEqual(cpus["loadgen"], [12, 13, 14, 15])

    def test_siblings_stay_together_when_numbered_apart(self):
        cpus = compare.allocate([[i, i + 4] for i in range(4)])
        self.assertEqual(cpus, {"server": [0, 1, 4, 5], "loadgen": [2, 3, 6, 7]})

    def test_small_machine_and_overrides(self):
        self.assertEqual(compare.allocate([[0]]), {"server": [0], "loadgen": [0]})
        self.assertEqual(compare.allocate(self.CORES, [0, 1], [2])["loadgen"], [2])
        for server, loadgen in (([0], [0]), ([0], [99]), ([0], None)):
            with self.subTest(server=server, loadgen=loadgen), self.assertRaises(SetupError):
                compare.allocate(self.CORES, server, loadgen)


class ScheduleTest(unittest.TestCase):
    def setUp(self):
        box = Sandbox()
        self.addCleanup(box.cleanup)
        self.config = config.load(box.write_config(arms=2, pairs=3, maxAttempts=2))
        hashes = {a.arm: compare.arm_hashes(self.config, a) for a in self.config.arms}
        self.comparison = compare.plan(self.config, hashes, datetime(2026, 1, 2, tzinfo=timezone.utc))

    def test_names(self):
        self.assertEqual(self.comparison["comparisonId"], "2026-01-02_test_S2")
        self.assertEqual(self.comparison["runs"][0]["runId"], "001_A_S2")

    def test_invalid_run_requeues_its_pair_right_away(self):
        runs = self.comparison["runs"]
        runs[0]["status"] = "valid"
        runs[1]["status"] = "valid"
        runs[2]["status"] = "invalid"
        compare.schedule_rerun(self.comparison, runs[2], 2)
        self.assertEqual(
            [(r["pairIndex"], r["attempt"], r["arm"], r["status"]) for r in self.comparison["runs"][2:6]],
            [(1, 1, "B", "invalid"), (1, 1, "A", "skipped"), (1, 2, "B", "planned"), (1, 2, "A", "planned")],
        )
        self.assertEqual(contract_checks.comparison_rules(self.comparison), [])
        again = self.comparison["runs"][4]
        again["status"] = "invalid"
        compare.schedule_rerun(self.comparison, again, 2)
        self.assertEqual(len(self.comparison["runs"]), 8)

    def test_step_order_comes_from_the_comparison_seed(self):
        scenario = {**self.config.scenario, "stepOrder": "shuffled", "steps": [{"entityCount": i} for i in range(8)]}
        self.config.scenario = scenario
        hashes = {a.arm: compare.arm_hashes(self.config, a) for a in self.config.arms}
        now = datetime(2026, 1, 2, tzinfo=timezone.utc)
        first = compare.plan(self.config, hashes, now)["stepOrder"]
        self.assertEqual(first, compare.plan(self.config, hashes, now)["stepOrder"])
        self.assertNotEqual(first, list(range(8)))


if __name__ == "__main__":
    unittest.main()
