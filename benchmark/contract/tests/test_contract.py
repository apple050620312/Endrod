"""驗證 schema、範例、情境檔、控制協定與手算案例彼此一致。"""

import copy
import json
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

import contract_checks as checks  # noqa: E402
import reference_metrics  # noqa: E402

EXAMPLES = ROOT / "examples"
BENCH_LINE = re.compile(r"(?:^|\s)BENCH (\{.*\})\s*$")


def refs(node):
    if isinstance(node, dict):
        if "$ref" in node:
            yield node["$ref"]
        for value in node.values():
            yield from refs(value)
    elif isinstance(node, list):
        for value in node:
            yield from refs(value)


def differences(expected, actual, path=""):
    """expected 有寫的欄位都要相符；數字容許 1e-6 的誤差。"""
    if isinstance(expected, dict) and isinstance(actual, dict):
        for key, value in expected.items():
            if key not in actual:
                yield f"{path}/{key} 缺少"
            else:
                yield from differences(value, actual[key], f"{path}/{key}")
    elif isinstance(expected, list) and isinstance(actual, list):
        if len(expected) != len(actual):
            yield f"{path} 長度不同"
        for index, (e, a) in enumerate(zip(expected, actual)):
            yield from differences(e, a, f"{path}/{index}")
    elif type(expected) in (int, float) and type(actual) in (int, float):
        if abs(expected - actual) > 1e-6:
            yield f"{path} 預期 {expected}，得到 {actual}"
    elif expected != actual:
        yield f"{path} 預期 {expected}，得到 {actual}"


class SchemaTest(unittest.TestCase):
    def test_schemas_are_valid_and_refs_resolve(self):
        for name, schema in checks.SCHEMAS.items():
            with self.subTest(schema=name):
                checks.Draft202012Validator.check_schema(schema)
                resolver = checks.REGISTRY.resolver(schema["$id"])
                for ref in refs(schema):
                    resolver.lookup(ref)

    def test_every_schema_has_examples(self):
        for name in checks.SCHEMAS.keys() - {"common"}:
            with self.subTest(schema=name):
                self.assertGreaterEqual(len(list((EXAMPLES / name).glob("valid-*.json"))), 1)
                self.assertGreaterEqual(len(list((EXAMPLES / name).glob("invalid-*.json"))), 2)

    def test_valid_examples_are_accepted(self):
        for path in sorted(EXAMPLES.glob("*/valid-*.json")):
            with self.subTest(example=path.relative_to(EXAMPLES).as_posix()):
                self.assertEqual(checks.leaf_errors(checks.schema_errors(path.parent.name, checks.load_json(path))), [])

    def test_invalid_examples_fail_for_the_documented_reason(self):
        expected = checks.load_json(EXAMPLES / "invalid-expectations.json")
        found = {p.relative_to(EXAMPLES).as_posix() for p in EXAMPLES.glob("*/invalid-*.json")}
        self.assertEqual(found, set(expected))
        for name, reason in expected.items():
            with self.subTest(example=name):
                path = EXAMPLES / name
                errors = checks.leaf_errors(checks.schema_errors(path.parent.name, checks.load_json(path)))
                self.assertIn((reason["path"], reason["keyword"]), errors)


class ScenarioTest(unittest.TestCase):
    def test_default_files(self):
        found = {}
        for path in sorted((ROOT / "scenarios").glob("*.json")):
            with self.subTest(scenario=path.name):
                doc = checks.load_json(path)
                found[doc["id"]] = doc
                self.assertEqual(path.name, f"{doc['id']}.default.json")
                self.assertEqual(checks.leaf_errors(checks.schema_errors("scenario", doc)), [])
                self.assertEqual(checks.scenario_rules(doc), [])
                self.assertEqual(doc["params"]["distance"], {"profile": "D7-4", "viewDistance": 7, "simulationDistance": 4})
        self.assertEqual(set(found), set(checks.SCHEMAS["common"]["$defs"]["definedScenarioId"]["enum"]))

    def test_cross_field_rules_reject_bad_scenarios(self):
        def edit(name, change):
            doc = checks.load_json(ROOT / "scenarios" / f"{name}.default.json")
            change(doc)
            return checks.scenario_rules(doc)

        cases = {
            "C01": edit("S2", lambda d: d["variants"].append({"unknown": 1})),
            "C02": edit("S2", lambda d: d["timing"]["settle"].update(minSeconds=10)),
            "C03": edit("S1b", lambda d: d["steps"].reverse()),
            "C04": edit("S2", lambda d: d["steps"].reverse()),
            "C05": edit("S2", lambda d: d["params"]["mobLoad"]["entityMix"].pop()),
            "C06": edit("S2", lambda d: d["params"]["mobLoad"].update(spreadChunks=11)),
            "C07": edit("S8", lambda d: d["params"]["churn"]["bridgeOffsetsChunks"].pop()),
        }
        for code, errors in cases.items():
            with self.subTest(rule=code):
                self.assertTrue(any(e.startswith(code) for e in errors), errors)


class RunTest(unittest.TestCase):
    def test_example_run_directory(self):
        self.assertEqual(checks.run_dir_errors(EXAMPLES / "run-dir"), [])

    def test_example_summary_matches_its_input(self):
        run_dir = EXAMPLES / "run-dir"
        run = checks.load_json(run_dir / "run.json")
        steps = [{"step": s["step"], "params": s["params"], "buckets": run["timing"]["measureSeconds"] // 5} for s in run["steps"]]
        rows = [checks.load_ndjson(run_dir / f"{n}.ndjson") for n in ("players", "regions", "rigs")]
        actual = reference_metrics.summarize(run["scenario"]["id"], steps, run["load"]["groups"], *rows)
        summary = checks.load_json(run_dir / "summary.json")
        self.assertEqual(list(differences(actual["derived"], summary["derived"])), [])
        self.assertEqual(list(differences(actual["steps"], summary["steps"])), [])

    def test_cross_field_rules_reject_bad_runs(self):
        run = checks.load_json(EXAMPLES / "run-dir" / "run.json")
        changes = {
            "C10": lambda d: d["timing"].update(t0UnixMs=1),
            "C11": lambda d: d.update(arm="B"),
            "C12": lambda d: d["load"].update(bots=3),
            "C13": lambda d: d["server"].update(viewDistance=10),
            "C14": lambda d: d["steps"][0].update(measureEndT=0),
            "C15": lambda d: d["steps"][0].update(status="aborted"),
        }
        for code, change in changes.items():
            with self.subTest(rule=code):
                doc = copy.deepcopy(run)
                change(doc)
                self.assertTrue(any(e.startswith(code) for e in checks.run_rules(doc)))

    def test_unfinished_dialogue_is_only_accepted_when_the_loadgen_died(self):
        died = "[80000] harness_error：loadgen 提早結束，結束代碼 3\n"
        messages = {False: "control.ndjson loadgen：結束時仍有指令沒有回覆", True: "control.ndjson loadgen：結束時停在 JOINED"}

        def abort(run, reasons=("harness_error",), status="invalid"):
            run["validity"].update(status=status, reasons=list(reasons))
            run["steps"][0].update(status="aborted", postcheck=[])

        def errors(change=abort, log=died, component="loadgen", idle=False):
            with tempfile.TemporaryDirectory() as temp:
                target = Path(temp) / "run"
                shutil.copytree(EXAMPLES / "run-dir", target)
                run = checks.load_json(target / "run.json")
                change(run)
                (target / "run.json").write_text(json.dumps(run), encoding="utf-8")
                if log is not None:
                    (target / "runner.log").write_text(log, encoding="utf-8")
                kept, silent = [], False
                for line in checks.load_ndjson(target / "control.ndjson"):
                    if line["ch"] == component:
                        if silent:
                            continue
                        # 從 measure 起就沒有任何回覆；idle 是連 measure 都還沒送出
                        silent = line["msg"].get("cmd") == "measure"
                        if silent and idle:
                            continue
                    kept.append(json.dumps(line) + "\n")
                (target / "control.ndjson").write_text("".join(kept), encoding="utf-8", newline="\n")
                return checks.run_dir_errors(target)

        self.assertEqual(errors(), [])
        self.assertEqual(errors(idle=True), [])
        self.assertEqual(errors(lambda run: abort(run, ("harness_error", "background_cpu"))), [])
        refused = {
            "沒有 runner.log": {"log": None},
            "是別的錯誤": {"log": "[80000] harness_error：系統取樣失敗：x\n"},
            "只是 loadgen 自己印的字": {"log": "loadgen stderr: " + died},
            "原因沒有列出來": {"change": lambda run: abort(run, ("background_cpu",))},
            "標成 valid": {"change": lambda run: None},
            "標成 failed": {"change": lambda run: abort(run, ("harness_error", "server_crash"), "failed")},
            "沒有標成中止": {"change": lambda run: run["validity"].update(status="invalid", reasons=["harness_error"])},
        }
        for name, options in refused.items():
            for idle, message in messages.items():
                with self.subTest(name, idle=idle):
                    self.assertIn(message, errors(**options, idle=idle))
        with self.subTest("別的元件沒回覆"):
            self.assertIn("control.ndjson metrics：結束時仍有指令沒有回覆", errors(component="metrics"))

    def test_mspt_fields_must_match_the_samples(self):
        row = {"msptSamples": [30, 10, 40, 20], "seconds": 0.2, "msptP50": 20, "msptP95": 40, "msptMax": 40, "util": 0.5}
        empty = dict.fromkeys(("msptP50", "msptP95", "msptMax", "util"))
        for good in ({}, {"seconds": 0.05, "util": 1.0}, {"seconds": 0, "util": None}, {"msptSamples": [], **empty}, {"msptSamples": None, **empty}):
            with self.subTest(good=good):
                self.assertIsNone(checks.mspt_fields_error(row | good))
        for bad in ({"msptP50": 25}, {"msptP95": 30}, {"msptMax": None}, {"util": 0.4}, {"util": None}, {"seconds": 0}, {"msptSamples": []}, {"msptSamples": [], **empty, "util": 0}):
            with self.subTest(bad=bad):
                self.assertIsNotNone(checks.mspt_fields_error(row | bad))

    def test_comparison_rules(self):
        base = checks.load_json(EXAMPLES / "comparison" / "valid-full-s2.json")
        self.assertEqual(checks.comparison_rules(base), [])
        changes = {
            "C20": lambda d: d["arms"][1].update(arm="A"),
            "C21": lambda d: d.update(stepOrder=[1]),
            "C22": lambda d: d.update(level="aa"),
            "C23": lambda d: d["scenario"].update(variants=[{}, {}, {}]),
            "C25": lambda d: d["runs"][1].update(runId=d["runs"][0]["runId"]),
            "C26": lambda d: d["runs"].pop(),
        }
        for code, change in changes.items():
            with self.subTest(rule=code):
                doc = copy.deepcopy(base)
                change(doc)
                self.assertTrue(any(e.startswith(code) for e in checks.comparison_rules(doc)))


class ProtocolTest(unittest.TestCase):
    def test_state_machine_covers_every_message(self):
        machine = checks.load_json(ROOT / "protocol" / "state-machine.json")["components"]
        for name, spec in machine.items():
            with self.subTest(component=name):
                commands = set(checks.SCHEMAS[f"{name}-command"]["$defs"])
                events = set(checks.SCHEMAS[f"{name}-event"]["$defs"])
                self.assertEqual(set(spec["commands"]), commands)
                used = {"error"} | set(spec["unsolicited"]) | {c["success"] for c in spec["commands"].values()}
                used |= {c["ack"]["event"] for c in spec["commands"].values() if "ack" in c}
                used |= {spec["progress"]["event"]} if "progress" in spec else set()
                self.assertEqual(used, events)

    def test_transcripts(self):
        expected = checks.load_json(EXAMPLES / "invalid-transcripts.json")
        for path in sorted((EXAMPLES / "transcripts").glob("*.ndjson")):
            name = path.relative_to(EXAMPLES).as_posix()
            with self.subTest(transcript=name):
                lines = checks.load_ndjson(path)
                for line in lines:
                    self.assertEqual(checks.leaf_errors(checks.schema_errors("control-line", line)), [])
                errors = checks.transcript_rules(lines)
                if path.name.startswith("valid-"):
                    self.assertEqual(errors, [])
                else:
                    self.assertTrue(any(expected[name] in e for e in errors), errors)

    def test_bench_lines_in_server_log(self):
        text = (EXAMPLES / "server-log.txt").read_text(encoding="utf-8")
        events = [json.loads(m[1]) for m in map(BENCH_LINE.search, text.splitlines()) if m]
        self.assertEqual([e["src"] for e in events], ["scenario", "metrics"])
        for event in events:
            self.assertEqual(checks.schema_errors("bench-event", event), [])


class MetricsCaseTest(unittest.TestCase):
    def test_hand_calculated_cases(self):
        cases = sorted(p for p in (ROOT / "metrics-cases").iterdir() if p.is_dir())
        self.assertGreaterEqual(len(cases), 5)
        for path in cases:
            with self.subTest(case=path.name):
                case = checks.load_json(path / "case.json")
                rows = {}
                for name in ("players", "regions", "rigs"):
                    file = path / f"{name}.ndjson"
                    rows[name] = checks.load_ndjson(file) if file.exists() else []
                    for row in rows[name]:
                        self.assertEqual(checks.leaf_errors(checks.schema_errors(f"{name}-line", row)), [])
                        if name == "regions":
                            self.assertIsNone(checks.mspt_fields_error(row))
                actual = reference_metrics.summarize(case["scenarioId"], case["steps"], case["groups"], *rows.values())
                self.assertEqual(list(differences(checks.load_json(path / "expected.json"), actual)), [])


if __name__ == "__main__":
    unittest.main()
