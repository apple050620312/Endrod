"""完整流程：假伺服器加假 loadgen，跑過每一種結束方式。"""

import os
import threading
import time
import unittest

from helpers import (
    CONSENT, FakeProbe, Sandbox, compare, contract_checks, read_json, read_ndjson, tiny_scenario,
    validation_errors,
)
from pathlib import Path


class RunCase(unittest.TestCase):
    def setUp(self):
        self.box = Sandbox()
        self.addCleanup(self.box.cleanup)

    def expect(self, run, status, reasons, allow_unfinished=False):
        root, comparison, run_dir, document = run
        validity = document["validity"]
        self.assertEqual((validity["status"], validity["reasons"]), (status, reasons), self.box.messages)
        self.assertEqual(comparison["runs"][0]["status"], status)
        self.assertEqual(validation_errors(run_dir, allow_unfinished), [], self.box.messages)
        # runner 自己丟出的例外也會記成 harness_error，不能讓它混過去
        self.assertNotIn("Traceback", "\n".join(self.box.messages))
        self.assertEqual(contract_checks.comparison_rules(read_json(root / "comparison.json")), [])
        return document

    def steps(self, document):
        return [s["status"] for s in document["steps"]]


class NormalTest(RunCase):
    def test_two_steps_produce_a_valid_run_directory(self):
        self.box = Sandbox(tiny_scenario(steps=2))
        self.addCleanup(self.box.cleanup)
        consent = (self.box.server / CONSENT).read_bytes()
        run = self.box.run()
        document = self.expect(run, "valid", [])
        run_dir = run[2]
        self.assertEqual(self.steps(document), ["measured", "measured"])
        for name in ("scenario.json", "os.ndjson", "control.ndjson", "server.log", "players.ndjson",
                     "config/server.properties"):
            self.assertTrue((run_dir / name).is_file(), name)
        self.assertTrue(read_ndjson(run_dir / "os.ndjson"))
        self.assertIn("-Dbench.runDir=<RUN_DIR>", document["jvm"]["args"])
        self.assertEqual(document["jvm"]["vendor"], "Fake Vendor")
        self.assertEqual(document["hardware"]["serverAffinityMask"].strip("0123456789ABCDEF"), "")
        # 本機路徑不可以出現在任何輸出裡
        home = str(Path.home()).lower()
        for path in run[0].rglob("*"):
            if path.is_file():
                text = path.read_text(encoding="utf-8", errors="replace").lower()
                for variant in (home, home.replace("\\", "/"), home.replace("\\", "\\\\")):
                    self.assertNotIn(variant, text, path.name)
        self.assertEqual((self.box.server / CONSENT).read_bytes(), consent)

    def test_abba_with_rigs_and_shuffled_steps(self):
        self.box = Sandbox(tiny_scenario("S3", steps=3))
        self.addCleanup(self.box.cleanup)
        root, comparison, run_dir, document = self.box.run(arms=2)
        self.assertEqual([r["status"] for r in comparison["runs"]], ["valid", "valid"], self.box.messages)
        self.assertEqual(sorted(comparison["stepOrder"]), [0, 1, 2])
        expected = [comparison["scenario"]["steps"][i] for i in comparison["stepOrder"]]
        self.assertEqual([s["params"] for s in document["steps"]], expected)
        for entry in comparison["runs"]:
            self.assertEqual(validation_errors(root / "runs" / entry["runId"]), [])
        self.assertEqual(compare.pairs_completed(comparison), 1)

    def test_the_validator_command_accepts_the_output(self):
        import subprocess
        import sys

        from helpers import CONTRACT

        run_dir = self.box.run()[2]
        result = subprocess.run(
            [sys.executable, str(CONTRACT / "validate.py"), "--run-dir", str(run_dir)], capture_output=True
        )
        self.assertEqual(result.returncode, 0, result.stdout.decode("utf-8", "replace"))

    def test_unstable_later_step_is_measured_and_marked(self):
        scenario = tiny_scenario(steps=2)
        scenario["timing"]["settle"]["maxSeconds"] = 40
        self.box = Sandbox(scenario)
        self.addCleanup(self.box.cleanup)
        document = self.expect(self.box.run(["unstable-later"]), "valid", [])
        self.assertEqual([s["settled"] for s in document["steps"]], [True, False])

    def test_loadgen_that_will_not_exit_is_killed(self):
        self.expect(self.box.run(loadgen_faults=["no-exit@loadgen"], loadgenExit=0.3), "valid", [])

    def test_errors_logged_by_test_plugins_do_not_count(self):
        self.expect(self.box.run(["plugin-exception"]), "valid", [])

    def test_post_run_command_receives_the_run_directory(self):
        command = [os.sys.executable, "-c", "import sys; open(sys.argv[1] + '/after.txt', 'w').close()", "{runDir}"]
        run_dir = self.box.run(config_extra={"postRun": [command]})[2]
        self.assertTrue((run_dir / "after.txt").is_file())

    def test_post_run_log_has_no_local_paths(self):
        command = [os.sys.executable, "-c", "import sys; print(sys.argv[1]); print(sys.argv[1], file=sys.stderr)", "{runDir}"]
        run_dir = self.box.run(config_extra={"postRun": [command]})[2]
        self.assertEqual((run_dir / "postrun.log").read_text(encoding="utf-8").split(), ["<RUN_DIR>"] * 2)

    def test_build_world_then_run_with_it(self):
        path = self.box.write_config()
        self.assertTrue(compare.build_worlds(self.box.context(path)), self.box.messages)
        archive = self.box.root / "worlds" / "S2-v1-var0.zip"
        import zipfile

        with zipfile.ZipFile(archive) as bundle:
            names = bundle.namelist()
        self.assertIn("world/level.dat", names)
        self.assertNotIn("world/session.lock", names)
        root, comparison = compare.run_comparison(self.box.context(path))
        self.assertEqual(comparison["runs"][0]["status"], "valid", self.box.messages)

    def test_failed_world_build_writes_no_archive(self):
        path = self.box.write_config(server_faults=["error@scenario.build"])
        self.assertFalse(compare.build_worlds(self.box.context(path)))
        self.assertNotIn("Traceback", "\n".join(self.box.messages))
        self.assertEqual(list((self.box.root / "worlds").iterdir()), [])


class ServerFaultTest(RunCase):
    def test_startup_failure(self):
        document = self.expect(self.box.run(["exit-at-start"]), "failed", ["server_crash"])
        self.assertEqual(self.steps(document), ["skipped"])

    def test_never_ready(self):
        run = self.box.run(["no-ready"], serverReady=0.5)
        self.expect(run, "invalid", ["harness_timeout"])

    def test_crash_while_preparing(self):
        self.expect(self.box.run(["crash@scenario.prepare"]), "failed", ["server_crash"], allow_unfinished=True)

    def test_crash_during_measurement(self):
        run = self.box.run(["crash-during@scenario.measure"])
        document = self.expect(run, "failed", ["server_crash"], allow_unfinished=True)
        self.assertEqual(self.steps(document), ["aborted"])
        self.assertIsNotNone(document["steps"][0]["measureStartT"])

    def test_one_command_without_reply(self):
        run = self.box.run(["hang@scenario.step"], scenario__step=0.5)
        self.expect(run, "invalid", ["harness_timeout"])

    def test_missing_measuring_ack(self):
        run = self.box.run(["no-ack@scenario.measure"], scenario__measure__ack=0.5)
        self.expect(run, "invalid", ["harness_timeout"])

    def test_missing_measured(self):
        run = self.box.run(["hang-after-ack@scenario.measure"], scenario__measure=0.5)
        self.expect(run, "invalid", ["harness_timeout"])

    def test_frozen_server(self):
        run = self.box.run(["freeze@scenario.check"], scenario__check=0.5, scenario__abort=0.3,
                           metrics__close=0.3, serverStop=0.3)
        self.expect(run, "failed", ["harness_timeout", "server_hang"], allow_unfinished=True)

    def test_stop_is_ignored(self):
        document = self.expect(self.box.run(["no-stop"], serverStop=0.5), "failed", ["server_hang"])
        self.assertEqual(self.steps(document), ["measured"])

    def test_error_reply(self):
        self.expect(self.box.run(["error@scenario.check"]), "invalid", ["harness_error"])

    def test_fatal(self):
        self.expect(self.box.run(["fatal@metrics.watch"]), "invalid", ["harness_error"])

    def test_garbage_output(self):
        self.expect(self.box.run(["garbage@scenario.step"], scenario__abort=0.5), "invalid", ["harness_error"])

    def test_garbage_instead_of_ready(self):
        self.expect(self.box.run(["garbage-ready"]), "invalid", ["harness_error"], allow_unfinished=True)

    def test_event_that_breaks_the_schema(self):
        run = self.box.run(["bad-schema@metrics.watch"], metrics__close=0.5)
        self.expect(run, "invalid", ["harness_error"])

    def test_reply_to_a_command_never_sent(self):
        run = self.box.run(["wrong-seq@scenario.prepare"], scenario__abort=0.5)
        # 紀錄忠實保留那則錯的回覆，契約檢查會指出它
        root, comparison, run_dir, document = run
        self.assertEqual(document["validity"]["reasons"], ["harness_error"])
        self.assertTrue(any("沒有對應的指令" in e for e in validation_errors(run_dir)))

    def test_ready_for_another_scenario_version(self):
        self.expect(self.box.run(["bad-ready"]), "invalid", ["harness_error"], allow_unfinished=True)

    def test_precheck_failure(self):
        document = self.expect(self.box.run(["check-fail"]), "invalid", ["precheck_failed"])
        self.assertEqual(self.steps(document), ["aborted"])
        self.assertFalse(document["steps"][0]["precheck"][1]["pass"])

    def test_postcheck_failure(self):
        document = self.expect(self.box.run(["postcheck-fail"]), "invalid", ["postcheck_failed"])
        self.assertEqual(self.steps(document), ["measured"])

    def test_warmup_never_stable(self):
        self.box.scenario["timing"]["warmup"]["maxSeconds"] = 40
        document = self.expect(self.box.run(["unstable"]), "invalid", ["warmup_unstable"])
        self.assertEqual(document["steps"][0]["settled"], False)

    def test_start_in_past(self):
        run = self.box.run(["start-in-past@scenario.measure"])
        self.expect(run, "invalid", ["harness_timeout"])

    def test_server_exception_in_log(self):
        document = self.expect(self.box.run(["exception"]), "failed", ["server_exception"], allow_unfinished=True)
        self.assertEqual(document["validity"]["status"], "failed")


class LoadgenFaultTest(RunCase):
    def test_exits_at_start(self):
        run = self.box.run(loadgen_faults=["exit-at-start@loadgen"])
        self.expect(run, "invalid", ["harness_error"], allow_unfinished=True)

    def test_never_ready(self):
        run = self.box.run(loadgen_faults=["no-ready@loadgen"], loadgenReady=0.5, loadgenExit=0.3)
        self.expect(run, "invalid", ["harness_timeout"], allow_unfinished=True)

    def test_output_is_not_json(self):
        run = self.box.run(loadgen_faults=["garbage-ready@loadgen"], loadgenExit=0.3)
        self.expect(run, "invalid", ["harness_error"], allow_unfinished=True)

    def test_join_error(self):
        self.expect(self.box.run(loadgen_faults=["error@loadgen.join"]), "invalid", ["harness_error"])

    def test_join_hangs(self):
        run = self.box.run(loadgen_faults=["hang@loadgen.join"], loadgen__join=0.5)
        self.expect(run, "invalid", ["harness_timeout"])

    def test_fatal_then_quit_and_exit_2(self):
        run = self.box.run(loadgen_faults=["fatal@loadgen.path"])
        self.expect(run, "invalid", ["harness_error"])
        events = [line["msg"].get("event") for line in read_ndjson(run[2] / "control.ndjson") if line["ch"] == "loadgen"]
        self.assertIn("bye", events)

    def test_crash_during_measurement(self):
        run = self.box.run(loadgen_faults=["crash@loadgen.measure"])
        # 契約允許這種 run 收不了尾，所以不用 allow_unfinished
        document = self.expect(run, "invalid", ["harness_error"])
        self.assertEqual(self.steps(document), ["aborted"])

    def test_frozen(self):
        run = self.box.run(loadgen_faults=["freeze@loadgen.path"], loadgen__path=0.5, loadgen__quit=0.3,
                           loadgenExit=0.3)
        self.expect(run, "invalid", ["harness_timeout"], allow_unfinished=True)

    def test_bot_kicked(self):
        document = self.expect(self.box.run(loadgen_faults=["kick@loadgen"]), "failed", ["bot_kicked"])
        self.assertEqual(self.steps(document), ["measured"])

    def test_bot_connection_lost(self):
        self.expect(self.box.run(loadgen_faults=["drop@loadgen"]), "failed", ["bot_kicked"])

    def test_bot_client_error(self):
        run = self.box.run(loadgen_faults=["client-error@loadgen"])
        document = self.expect(run, "invalid", ["bot_disconnect_client"])
        self.assertEqual(document["validity"]["checks"]["clientDisconnects"]["value"], 1)

    def test_bots_send_too_slowly(self):
        self.expect(self.box.run(loadgen_faults=["low-rate@loadgen"]), "invalid", ["loadgen_rate"])


class EnvironmentTest(RunCase):
    def test_low_memory_does_not_start_anything(self):
        run = self.box.run(probe=FakeProbe(availableMb=4000.0), arms=2)
        root, comparison, run_dir, document = run
        self.assertEqual(document["validity"]["reasons"], ["low_memory"])
        self.assertEqual(document["validity"]["checks"]["availableMemoryMinMb"],
                         {"value": 4000.0, "limit": 8192, "pass": False})
        self.assertEqual([r["status"] for r in comparison["runs"]], ["invalid", "planned"])
        self.assertEqual(list(self.box.pids.iterdir()), [])
        self.assertEqual(validation_errors(run_dir), [])

    def test_busy_machine_does_not_start_anything(self):
        document = self.box.run(probe=FakeProbe(cpuTotalPct=80.0))[3]
        self.assertEqual(document["validity"]["reasons"], ["background_cpu"])
        self.assertEqual(list(self.box.pids.iterdir()), [])

    def test_canary_drift_reruns_the_whole_pair(self):
        # 基準量三次，之後每個 run 前後各一次，後面那次慢了兩成
        values = iter([1.0, 1.0, 1.0] + [1.0, 1.2] * 4)

        def canary(spec):
            value = next(values)
            return {"single": value, "multi": value}

        root, comparison, run_dir, document = self.box.run(canary=canary, arms=2, config_extra={"maxAttempts": 2})
        self.assertEqual(document["validity"]["reasons"], ["canary_drift"])
        # 量測後才判定的環境原因也要讓執行的人看到
        self.assertIn("001_A_S2：invalid canary_drift", self.box.messages)
        self.assertEqual(
            [(r["arm"], r["attempt"], r["status"]) for r in comparison["runs"]],
            [("A", 1, "invalid"), ("B", 1, "skipped"), ("A", 2, "invalid"), ("B", 2, "skipped")],
        )
        self.assertEqual(contract_checks.comparison_rules(comparison), [])
        self.assertEqual(compare.pairs_completed(comparison), 0)

    def test_interrupt_before_the_first_run_leaves_it_planned(self):
        self.box.make_worlds()
        options = self.box.options()
        options.stop_event.set()
        root, comparison = compare.run_comparison(self.box.context(self.box.write_config(), options))
        self.assertEqual([r["status"] for r in comparison["runs"]], ["planned"])
        self.assertEqual(list((root / "runs").iterdir()), [])
        self.assertEqual(list(self.box.pids.iterdir()), [])

    def test_interrupt_stops_cleanly(self):
        self.box.make_worlds()
        options = self.box.options(scenario__abort=1)
        path = self.box.write_config(server_faults=["hang@scenario.prepare"])

        def interrupt():
            # 等 prepare 真的送出再中斷。用固定秒數的話，電腦忙的時候 run 可能還沒開始
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                for log in (self.box.root / "out").glob("*/runs/*/control.ndjson"):
                    if b'"prepare"' in log.read_bytes():
                        return options.stop_event.set()
                time.sleep(0.02)
            options.stop_event.set()

        threading.Thread(target=interrupt, daemon=True).start()
        root, comparison = compare.run_comparison(self.box.context(path, options))
        document = read_json(root / "runs" / comparison["runs"][0]["runId"] / "run.json")
        self.assertEqual(document["validity"]["reasons"], ["harness_error"])


if __name__ == "__main__":
    unittest.main()
