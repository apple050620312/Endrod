"""比對程式自己的測試：python -m unittest test_run。不需要伺服器。"""
import argparse
import contextlib
import copy
import io
import json
import tempfile
import unittest
from pathlib import Path

import run


def result(identifier, values, invariants=None, status="ok", error=None):
    return {"type": "result", "id": identifier, "status": status, "error": error, "values": values, "invariants": invariants or {}, "info": {"n": 1}}


EXPECTED = {"format": run.FORMAT, "suite": "abc", "server": "Paper", "version": "x", "runs": 3, "scenarios": {
    "a.one": {"values": {"log": ["x", "y"], "flag": True}, "invariants": []},
    "a.two": {"values": {"lost": 0}, "invariants": ["enough"]},
    "b.three": {"values": {"n": 1}, "invariants": []}}}
GOOD = [{"type": "plan", "format": run.FORMAT, "suite": "abc", "server": "Paper", "chaos": False, "only": "", "scenarios": ["a.one", "a.two", "b.three"]},
        {"type": "setup", "ok": True},
        {"type": "start", "id": "a.one"}, result("a.one", {"flag": True, "log": ["x", "y"]}),
        {"type": "start", "id": "a.two"}, result("a.two", {"lost": 0}, {"enough": True}),
        {"type": "start", "id": "b.three"}, result("b.three", {"n": 1}),
        {"type": "end", "ran": 3}]


class CompareTest(unittest.TestCase):
    def check(self, lines, expected=EXPECTED):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "r.jsonl"
            path.write_text("\n".join(x if isinstance(x, str) else json.dumps(x) for x in lines), encoding="utf-8")
            verdicts, problems = run.compare_run(expected, run.Run(path))
        return {k: v for k, (v, _) in verdicts.items()}, problems

    def changed(self, index, **fields):
        lines = copy.deepcopy(GOOD)
        lines[index].update(fields)
        return lines

    def test_identical_passes(self):
        verdicts, problems = self.check(GOOD)
        self.assertEqual({run.SAME}, set(verdicts.values()))
        self.assertEqual([], problems)

    def test_empty_file_is_all_missing(self):
        verdicts, problems = self.check([])
        self.assertEqual({run.MISSING}, set(verdicts.values()))
        self.assertTrue(problems)

    def test_plan_without_results_is_all_missing(self):
        verdicts, problems = self.check(GOOD[:2])
        self.assertEqual({run.MISSING}, set(verdicts.values()))
        self.assertIn("沒有執行到最後", problems)

    def test_started_but_no_result(self):
        verdicts, _ = self.check([x for x in GOOD if not (x["type"] == "result" and x["id"] == "a.two")])
        self.assertEqual(run.MISSING, verdicts["a.two"])
        self.assertEqual(run.SAME, verdicts["a.one"])

    def test_result_without_values_is_missing(self):
        self.assertEqual(run.MISSING, self.check(self.changed(3, values={}))[0]["a.one"])

    def test_changed_value(self):
        self.assertEqual(run.DIFFERENT, self.check(self.changed(3, values={"flag": True, "log": ["y", "x"]}))[0]["a.one"])

    def test_true_is_not_one(self):
        self.assertEqual(run.DIFFERENT, self.check(self.changed(7, values={"n": True}))[0]["b.three"])
        self.assertEqual(run.DIFFERENT, self.check(self.changed(3, values={"flag": 1, "log": ["x", "y"]}))[0]["a.one"])

    def test_missing_and_extra_keys(self):
        self.assertEqual(run.DIFFERENT, self.check(self.changed(3, values={"flag": True}))[0]["a.one"])
        self.assertEqual(run.DIFFERENT, self.check(self.changed(7, values={"n": 1, "m": 1}))[0]["b.three"])

    def test_invariants(self):
        self.assertEqual(run.DIFFERENT, self.check(self.changed(5, invariants={"enough": False}))[0]["a.two"])
        self.assertEqual(run.DIFFERENT, self.check(self.changed(5, invariants={}))[0]["a.two"])
        self.assertEqual(run.DIFFERENT, self.check(self.changed(5, invariants={"enough": "true"}))[0]["a.two"])

    def test_exception_and_timeout_even_with_right_values(self):
        self.assertEqual(run.EXCEPTION, self.check(self.changed(3, status="exception", error="E"))[0]["a.one"])
        self.assertEqual(run.TIMEOUT, self.check(self.changed(3, status="timeout"))[0]["a.one"])
        self.assertEqual(run.EXCEPTION, self.check(self.changed(3, status="skipped"))[0]["a.one"])

    def test_duplicate_result(self):
        self.assertEqual(run.DIFFERENT, self.check(GOOD[:4] + GOOD[3:])[0]["a.one"])

    def test_overall_problems(self):
        for lines in (self.changed(0, suite="other"), self.changed(0, chaos=True), self.changed(0, scenarios=["a.one"]),
                      self.changed(1, ok=False, error="E"), self.changed(1, ok=False), self.changed(1, warnings=["w"]), GOOD[:-1], GOOD + ['{"type":"resu'], GOOD + [result("z.extra", {"n": 1})]):
            self.assertTrue(self.check(lines)[1])

    def test_info_is_ignored(self):
        self.assertEqual(({k: run.SAME for k in EXPECTED["scenarios"]}, []), self.check(self.changed(3, info={"n": 999})))

    def merged(self, *batches):
        with tempfile.TemporaryDirectory() as folder:
            paths = []
            for number, lines in enumerate(batches):
                path = Path(folder) / f"{number}.jsonl"
                path.write_text("\n".join(x if isinstance(x, str) else json.dumps(x) for x in lines), encoding="utf-8")
                paths.append(str(path))
            out = Path(folder) / "all.jsonl"
            with contextlib.redirect_stdout(io.StringIO()):
                run.merge(argparse.Namespace(results=paths, out=str(out)))
            return self.check(out.read_text(encoding="utf-8").splitlines())

    def test_merge(self):
        last = result("b.three", {"n": 1})
        done = {"type": "disable", "finished": True}
        first = [*GOOD[:4], GOOD[-1], last, done]
        second = [*GOOD[:2], *GOOD[4:6], GOOD[-1], last, done]
        verdicts, problems = self.merged(first, second)
        self.assertEqual(({k: run.SAME for k in EXPECTED["scenarios"]}, []), (verdicts, problems))
        # 少一批
        self.assertEqual(run.MISSING, self.merged(first)[0]["a.two"])
        # 每一批都有的情境，其中一批的結果不同
        self.assertEqual(run.DIFFERENT, self.merged(first, [*second[:-2], result("b.three", {"n": 2}), done])[0]["b.three"])
        # 有一批沒跑到最後、沒正常停用、布置失敗、或檔案不完整
        for broken in (second[:4] + second[5:], second[:-1], [second[0], {"type": "setup", "ok": False, "error": "E"}, *second[2:]],
                       [second[0], *second[2:]], [*second, '{"type":"resu']):
            self.assertTrue(self.merged(first, broken)[1])
        for refused in ([{**GOOD[0], "suite": "other"}, *second[1:]], []):
            with self.assertRaises(run.Problem):
                self.merged(first, refused)

    def test_empty_expected_is_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "e.json"
            for text in ("", "{}", json.dumps({**EXPECTED, "scenarios": {}})):
                path.write_text(text, encoding="utf-8")
                with self.assertRaises(run.Problem):
                    run.load_expected(path)


class ExpectedTest(unittest.TestCase):
    def test_expected_matches_scenario_sources(self):
        """情境原始碼改過而標準答案沒有更新時，每次比對都會變成版本不同。"""
        for path in sorted(run.EXPECTED.parent.glob("*.json")):
            with self.subTest(path.name):
                self.assertEqual(run.suite_hash(), json.loads(path.read_text(encoding="utf-8"))["suite"])


class DocsTest(unittest.TestCase):
    def test_every_scenario_has_english_description(self):
        english = json.loads(run.ENGLISH.read_text(encoding="utf-8"))
        self.assertEqual([], [i for i in run.load_expected(run.EXPECTED)["scenarios"] if not english.get(i)])


if __name__ == "__main__":
    unittest.main()
