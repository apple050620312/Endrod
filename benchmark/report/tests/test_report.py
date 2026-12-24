"""報表工具的測試。合成資料都由 synth.py 以固定種子產生，不是量測結果。

在專案根目錄執行：
.venv/Scripts/python.exe -m unittest discover -s benchmark/report/tests
"""

from __future__ import annotations

import contextlib
import io
import json
import random
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parent.parent
CONTRACT = ROOT.parent / "contract"
sys.path[:0] = [str(ROOT), str(CONTRACT)]

import analysis  # noqa: E402
import build_report  # noqa: E402
import load  # noqa: E402
import metrics  # noqa: E402
import render  # noqa: E402
import stats  # noqa: E402
import synth  # noqa: E402

try:
    import contract_checks  # noqa: E402  需要 jsonschema
except ImportError:
    contract_checks = None

RESAMPLES = 600
ONE_STEP = [{"entityCount": 10000}]


def load_json(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def edit_json(path, change):
    value = load_json(path)
    change(value)
    load.write_json(Path(path), value)


class MetricCases(unittest.TestCase):
    def assert_subset(self, expected, actual, where):
        if isinstance(expected, dict):
            for key, value in expected.items():
                self.assertIn(key, actual, where)
                self.assert_subset(value, actual[key], f"{where}.{key}")
        elif isinstance(expected, list):
            self.assertEqual(len(expected), len(actual), where)
            for index, value in enumerate(expected):
                self.assert_subset(value, actual[index], f"{where}[{index}]")
        elif isinstance(expected, float) or (type(expected) is int and isinstance(actual, float)):
            self.assertIsNotNone(actual, where)
            self.assertAlmostEqual(expected, actual, delta=1e-6, msg=where)
        else:
            self.assertEqual(expected, actual, where)

    def test_hand_calculated_cases(self):
        cases = sorted(p for p in (CONTRACT / "metrics-cases").iterdir() if p.is_dir())
        self.assertGreaterEqual(len(cases), 5)
        for folder in cases:
            with self.subTest(case=folder.name):
                case, expected = load_json(folder / "case.json"), load_json(folder / "expected.json")
                problems = []
                rows = {
                    kind: load.read_rows(folder / f"{kind}.ndjson", kind, False, problems)
                    if (folder / f"{kind}.ndjson").exists() else []
                    for kind in ("players", "regions", "rigs")
                }
                self.assertEqual(problems, [])
                steps = metrics.summarize_steps(case["scenarioId"], case["groups"], case["steps"], **rows)
                actual = {
                    "steps": steps,
                    "derived": metrics.derived(
                        case["scenarioId"], [s.get("params", {}) for s in case["steps"]], dict(enumerate(steps))
                    ),
                }
                self.assert_subset(expected, actual, folder.name)


class Statistics(unittest.TestCase):
    def test_wilcoxon_exact_values(self):
        for pairs, minimum in ((5, 0.0625), (6, 0.03125), (7, 0.015625), (8, 0.0078125)):
            self.assertAlmostEqual(stats.wilcoxon_signed_rank(list(range(1, pairs + 1))), minimum)
        self.assertEqual(stats.wilcoxon_signed_rank([0, 0, 0]), 1.0)
        self.assertEqual(stats.wilcoxon_signed_rank([-1, 1, -2, 2]), 1.0)

    def test_holm(self):
        for actual, wanted in zip(stats.holm([0.04, 0.01, 0.03]), [0.06, 0.03, 0.06]):
            self.assertAlmostEqual(actual, wanted)

    def test_bootstrap_is_reproducible(self):
        data = [1.0, 2.0, 1.5, 3.0, 2.5, 0.5, 2.2, 1.1]
        first = stats.bootstrap_median_ci(data, "seed", 2000)
        self.assertEqual(first, stats.bootstrap_median_ci(data, "seed", 2000))
        self.assertGreater(first[0], 0)

    def test_false_positive_rate_without_difference(self):
        generator, hits, trials = random.Random(5), 0, 1500
        for _ in range(trials):
            family = [stats.wilcoxon_signed_rank([generator.gauss(0, 1) for _ in range(8)]) for _ in range(3)]
            hits += min(stats.holm(family)) < 0.05
        self.assertLess(hits / trials, 0.05)

    def test_percentile_is_nearest_rank(self):
        self.assertEqual(metrics.nearest_rank(range(1, 101), 95), 95)
        self.assertEqual(metrics.nearest_rank([10, 20, 30, 40], 50), 20)
        self.assertIsNone(metrics.nearest_rank([], 50))

    def test_gc_log(self):
        line = "[2027-01-15T08:00:{:02d}.000+0000][{}s][info][gc          ] GC({}) Pause Young (Normal) (G1 Evacuation Pause) {}M->{}M(4096M) {}ms"
        text = "\n".join([line.format(1, 1.0, 0, 500, 100, 8.0), line.format(11, 11.0, 1, 1100, 200, 12.0)])
        start = 1_800_000_000_000
        gc = metrics.parse_gc_log(text, start)
        found = metrics._gc_metrics(gc, {"measureStartT": 5000, "measureEndT": 15000})
        self.assertEqual(found, {"gcPauseP99Ms": 12.0, "gcPauseTotalMs": 12.0,
                                 "allocationMbPerSec": 100.0, "heapAfterGcMb": 200.0})
        self.assertIsNone(metrics.parse_gc_log("unknown format", start))


class Synthetic(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.base = Path(cls.temp.name)
        cls.aa = cls.make("aa", level="aa", seed=11, steps=ONE_STEP, noise=0.005)
        cls.s8 = synth.generate(cls.base / "s8", "S8", seed=12)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    @classmethod
    def make(cls, name, scenario="S2", **options):
        return synth.generate(cls.base / name, scenario, **options)

    def report(self, directory, aa=None, s8=None):
        return analysis.build_report(
            load.load_comparison(directory),
            aa=load.load_comparison(aa) if aa else None,
            s8=load.load_comparison(s8) if s8 else None,
            resamples=RESAMPLES,
        )

    def verdicts(self, report):
        return {e["metric"]: e["verdict"] for e in report["tests"]}

    def test_known_improvement_is_detected(self):
        directory = self.make("better", effect=0.3, steps=ONE_STEP, seed=1)
        report = self.report(directory, aa=self.aa, s8=self.s8)
        # make 出來的 B 版 jar 和 S8 的 jar-B 相同
        self.assertEqual(self.verdicts(report)["perceivedTps"], "improved")
        self.assertEqual(self.verdicts(report)["worstRegionTps.withPlayers.rank.1"], "improved")
        self.assertEqual(report["conclusion"]["headlines"][0]["tone"], "good")

    def test_known_regression_is_detected(self):
        directory = self.make("worse", effect=-0.25, steps=ONE_STEP, seed=2)
        self.assertEqual(self.verdicts(self.report(directory, aa=self.aa))["perceivedTps"], "regressed")

    def test_no_claim_without_noise_and_correctness_data(self):
        directory = self.make("unconfirmed", effect=0.3, steps=ONE_STEP, seed=3)
        report = self.report(directory)
        entry = next(e for e in report["tests"] if e["metric"] == "perceivedTps")
        self.assertEqual(entry["verdict"], "better_unconfirmed")
        self.assertEqual(len(entry["unmetConditions"]), 2)

    def test_no_difference_is_not_reported(self):
        for seed in (21, 22, 23, 24):
            directory = self.make(f"same{seed}", effect=0.0, steps=ONE_STEP, seed=seed)
            report = self.report(directory, aa=self.aa, s8=self.s8)
            self.assertFalse(
                {"improved", "regressed", "better_unconfirmed"} & set(self.verdicts(report).values()), seed
            )

    def test_too_few_pairs_refuses_to_conclude(self):
        directory = self.make("few", effect=0.6, pairs=3, level="quick", steps=ONE_STEP)
        report = self.report(directory, aa=self.aa, s8=self.s8)
        self.assertEqual(self.verdicts(report)["perceivedTps"], "direction_only")
        self.assertIn("不能下結論", report["conclusion"]["headlines"][0]["text"])
        directory = self.make("six", effect=0.6, pairs=6, level="sweep", steps=ONE_STEP)
        self.assertEqual(self.verdicts(self.report(directory))["perceivedTps"], "direction_only")

    def test_dropped_pairs_can_make_full_run_insufficient(self):
        fail = {("B", 0): "server_crash", ("B", 1): "server_crash"}
        report = self.report(self.make("seven", effect=0.3, steps=ONE_STEP, fail=fail), aa=self.aa, s8=self.s8)
        entry = next(e for e in report["tests"] if e["metric"] == "perceivedTps")
        self.assertEqual((entry["n"], entry["verdict"]), (6, "insufficient"))

    def test_failed_run_is_in_the_conclusion_and_blocks_claims(self):
        directory = self.make("failed", effect=0.3, steps=ONE_STEP, fail={("B", 0): "server_crash"})
        report = self.report(directory, aa=self.aa, s8=self.s8)
        entry = next(e for e in report["tests"] if e["metric"] == "perceivedTps")
        self.assertEqual((entry["n"], entry["verdict"]), (7, "better_unconfirmed"))
        self.assertIn("失敗", report["conclusion"]["headlines"][0]["text"])
        self.assertTrue(any("server_crash" in w["text"] for w in report["conclusion"]["warnings"]))

    def test_invalid_pair_is_replaced_by_its_rerun(self):
        directory = self.make("invalid", effect=0.3, steps=ONE_STEP, invalid={("A", 1): "background_cpu"})
        report = self.report(directory)
        entry = next(e for e in report["tests"] if e["metric"] == "perceivedTps")
        self.assertEqual(entry["n"], 8)
        self.assertEqual(sum(not r["used"] for r in report["runs"]), 1)
        self.assertEqual(len(entry["values"]["B"]), 9)

    def test_run_whose_loadgen_died_never_enters_the_statistics(self):
        directory = self.make("loadgen-died", effect=0.3, steps=ONE_STEP, invalid={("B", 1): "harness_error"})
        comparison = json.loads((directory / "comparison.json").read_text(encoding="utf-8"))
        run_id = next(r["runId"] for r in comparison["runs"] if r["status"] == "invalid")
        before = self.report(directory)
        # 中斷前寫出的資料不管多離譜，都不可以影響任何結論
        path = directory / "runs" / run_id / "players.ndjson"
        rows = [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines()]
        synth._ndjson(path, [{**row, "ticks": 0} for row in rows[: len(rows) // 2]])
        after = self.report(directory)
        for part in ("conclusion", "answers", "tests", "reference", "secondary"):
            self.assertEqual(after[part], before[part], part)
        self.assertEqual(after["failures"]["B"]["invalid"], [{"runId": run_id, "reasons": ["harness_error"]}])
        self.assertFalse(next(r for r in after["runs"] if r["runId"] == run_id)["used"])

    def test_extreme_and_missing_data_do_not_crash(self):
        directory = self.make("broken-data", effect=0.3, steps=ONE_STEP)
        runs = sorted((directory / "runs").iterdir())
        with (runs[0] / "players.ndjson").open("a", encoding="utf-8", newline="\n") as handle:
            handle.write('garbage\n{"ticks":NaN}\n{"step":0,"bucket":0,"player":"b0000","ticks":1e999}\n[1]\n{"trunc')
        (runs[1] / "regions.ndjson").unlink()
        (runs[2] / "run.json").unlink()
        (runs[3] / "players.ndjson").write_bytes(b"\xff\xfe\x00\n")
        (runs[4] / "players.ndjson").write_bytes(b"")
        rows = [json.loads(x) for x in (runs[5] / "players.ndjson").read_text(encoding="utf-8").splitlines()]
        rows[0]["ticks"], rows[1]["seconds"], rows[2]["seconds"] = 10**12, 0, 1e-300
        synth._ndjson(runs[5] / "players.ndjson", rows)
        report = build_report.build(directory, resamples=RESAMPLES)
        flagged = {r["runId"] for r in report["runs"] if r["problems"]}
        self.assertTrue({runs[i].name for i in range(5)} <= flagged)
        entry = next(e for e in report["tests"] if e["metric"] == "perceivedTps")
        self.assertEqual(entry["verdict"], "incomplete")
        self.assertTrue(all(v["value"] <= 20 for values in entry["values"].values() for v in values))

    def test_no_usable_data_at_all(self):
        directory = self.make("empty", steps=ONE_STEP, pairs=8)
        for path in (directory / "runs").glob("*/players.ndjson"):
            path.write_bytes(b"")
        report = build_report.build(directory, resamples=RESAMPLES)
        self.assertEqual(self.verdicts(report)["perceivedTps"], "insufficient")

    def assert_refused(self, directory, **options):
        with self.assertRaises(load.Incompatible):
            build_report.build(directory, resamples=RESAMPLES, **options)
        self.assertFalse((directory / "report").exists())
        self.assertFalse(list(directory.glob("runs/*/summary.json")))

    def test_different_versions_are_refused(self):
        for name, change in (
            ("scenario-version", lambda run: run["scenario"].update(version=2)),
            ("schema-version", lambda run: run.update(schemaVersion=2)),
            ("params", lambda run: run["scenario"]["params"].update(offsetChunks=3)),
            ("world", lambda run: run["scenario"].update(worldSha256="0" * 64)),
        ):
            with self.subTest(name):
                directory = self.make(f"refuse-{name}", steps=ONE_STEP)
                edit_json(sorted((directory / "runs").iterdir())[-1] / "run.json", change)
                self.assert_refused(directory)
                error = io.StringIO()
                with contextlib.redirect_stderr(error):
                    self.assertEqual(build_report.main([str(directory)]), 2)
                self.assertIn("拒絕比較", error.getvalue())

    def test_reference_inputs_must_match(self):
        other = self.make("aa-v2", level="aa", steps=ONE_STEP)
        edit_json(other / "comparison.json", lambda c: c["scenario"].update(version=2))
        for path in other.glob("runs/*/run.json"):
            edit_json(path, lambda run: run["scenario"].update(version=2))
        self.assert_refused(self.make("needs-aa", steps=ONE_STEP), aa=other)

    def test_biased_aa_is_flagged(self):
        directory = self.make("aa-bias", level="aa", steps=ONE_STEP, effect=0.3)
        self.assertEqual(self.verdicts(self.report(directory))["perceivedTps"], "aa_bias")

    def test_s3_distance_and_rigs(self):
        directory = self.make("s3", "S3", effect=0.3, seed=4)
        report = self.report(directory)
        a, b = report["answers"][0]["arms"]
        self.assertGreater(a["results"][0]["median"], b["results"][0]["median"])
        self.assertEqual((a["correctness"]["verdict"], b["correctness"]["verdict"]), ("pass", "pass"))
        directory = self.make("s3-broken", "S3", effect=0.3, broken=("B",))
        a, b = self.report(directory)["answers"][0]["arms"]
        self.assertEqual((a["correctness"]["verdict"], b["correctness"]["verdict"]), ("pass", "fail"))
        self.assertGreater(b["rigFailedSteps"], 0)
        self.assertEqual(self.report(directory)["conclusion"]["headlines"][0]["text"], "B：紅石或漏斗計數不正確")

    def test_s8_answers_correct_or_not(self):
        directory = self.make("s8-broken", "S8", broken=("B",))
        texts = [h["text"] for h in self.report(directory)["conclusion"]["headlines"]]
        self.assertEqual(texts, ["A：正確（這次沒有抓到錯誤）", "B：不正確"])
        directory = self.make("s8-crash", "S8", fail={("B", 2): "server_crash"})
        self.assertIn("無法判定", self.report(directory)["conclusion"]["headlines"][1]["text"])
        gate = analysis.s8_gate(load.load_comparison(self.make("s2-gate", steps=ONE_STEP)),
                                load.load_comparison(self.base / "s8-broken"))
        self.assertEqual(gate, {"A": "pass", "B": "fail"})

    def test_s1b_separation(self):
        report = self.report(self.make("s1b", "S1b", effect=0.3, seed=6))
        a, b = report["answers"][0]["arms"]
        self.assertEqual([r["median"] for r in a["results"]], [96, 96])
        self.assertLess(b["results"][0]["median"], 96)

    def test_distance_beyond_the_ladder_is_not_treated_as_a_number(self):
        report = self.report(self.make("censored", "S1b", effect=-1.0))
        entry = report["tests"][0]
        self.assertEqual((entry["n"], entry["beyondRange"]), (0, {"B": 8}))
        self.assertEqual(entry["verdict"], "insufficient")
        self.assertIn("落在階梯範圍外", report["answers"][0]["arms"][1]["results"][0]["text"])

    def test_output_is_self_contained(self):
        directory = self.make("html", effect=0.3, pairs=8)
        build_report.build(directory, resamples=RESAMPLES)
        page = (directory / "report" / "report.html").read_text(encoding="utf-8")
        self.assertIsNone(re.search(r"https?://|<script|<link|<img|@import|url\(", page))
        self.assertIn("合成資料，不是量測結果", page)
        self.assertLess(page.index("<h2>結論</h2>"), page.index("<h2>數值</h2>"))
        self.assertLess(page.index("<h2>數值</h2>"), page.index("<h2>限制</h2>"))
        self.assertIn("default-src 'none'", page)

    def test_text_from_input_files_cannot_inject_html(self):
        def taint(value, key=None):
            if isinstance(value, dict):
                return {taint(k): taint(v, k) for k, v in value.items()}
            if isinstance(value, list):
                return [taint(v) for v in value]
            if value in ("A", "B") or key in ("label", "version", "pairsPlanned", "offsetChunks", "comparisonId"):
                return f"<i>{value}"
            return value

        for scenario in ("S1b", "S2", "S3", "S8"):
            with self.subTest(scenario=scenario):
                report = self.report(self.make(f"inject-{scenario}", scenario, effect=0.3, pairs=8))
                page = render.render(taint(report))
                self.assertIn("&lt;i&gt;B", page)
                self.assertNotIn("<i>", page)


@unittest.skipUnless(contract_checks, "需要 jsonschema 才能用契約驗證器檢查輸出")
class ContractValidation(unittest.TestCase):
    def test_synthetic_inputs_and_summaries_match_schemas(self):
        with tempfile.TemporaryDirectory() as temp:
            for scenario in ("S1b", "S2", "S3", "S8"):
                with self.subTest(scenario):
                    directory = synth.generate(Path(temp) / scenario, scenario, pairs=7, measure_seconds=10,
                                               fail={("B", 0): "server_crash"})
                    build_report.build(directory, resamples=50)
                    comparison = load_json(directory / "comparison.json")
                    self.assertEqual(contract_checks.schema_errors("comparison", comparison), [])
                    self.assertEqual(contract_checks.comparison_rules(comparison), [])
                    for run in (directory / "runs").iterdir():
                        errors = contract_checks.run_dir_errors(run)
                        # 合成資料不產生協定紀錄與 bot 紀錄
                        self.assertEqual(
                            [e for e in errors if not re.fullmatch(r"C31 缺少 (control|loadgen)\.ndjson", e)], [], run.name
                        )

    def test_example_run_directory(self):
        source = CONTRACT / "examples" / "run-dir"
        run = load_json(source / "run.json")
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            folder = directory / "runs" / run["runId"]
            shutil.copytree(source, folder)
            server = run["server"]
            load.write_json(directory / "comparison.json", {
                "schemaVersion": 1, "comparisonId": run["comparisonId"], "createdAtUtc": run["startedAtUtc"],
                "level": "smoke", "seed": 1, "scenario": load_json(source / "scenario.json"), "stepOrder": [0],
                "arms": [{"arm": "A", "label": "folia", "serverKind": server["kind"], "commit": server["commit"],
                          "jarSha256": server["jarSha256"], "configSha256": server["configSha256"]}],
                "pairs": 1, "ordering": "single", "primaryMetrics": ["perceivedTps"],
                "runs": [{"runId": run["runId"], "arm": "A", "pairIndex": 0, "orderInPair": 0, "attempt": 1,
                          "variantIndex": 0, "status": "valid"}],
            })
            build_report.build(directory, resamples=50)
            self.assertEqual(contract_checks.run_dir_errors(folder), [])
            actual, expected = load_json(folder / "summary.json"), load_json(source / "summary.json")
            # 範例目錄沒有 gc.log，GC 欄位只能是 null
            for step in expected["steps"]:
                for key in ("gcPauseP99Ms", "gcPauseTotalMs", "allocationMbPerSec", "heapAfterGcMb"):
                    step["aux"][key] = None
            MetricCases.assert_subset(self, expected, actual, "summary")

    assert_subset = MetricCases.assert_subset


if __name__ == "__main__":
    unittest.main()
