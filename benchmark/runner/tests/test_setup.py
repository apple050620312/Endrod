"""不符合條件時要在啟動任何東西之前停下來。"""

import os
import signal
import socket
import unittest
import zipfile
from unittest import mock

from helpers import CONSENT, Sandbox, compare, config, contract_checks, read_json, tiny_scenario, write_json
from bench_runner import cli, guard, workspace
from bench_runner.guard import SetupError


class SetupCase(unittest.TestCase):
    def setUp(self):
        self.box = Sandbox()
        self.addCleanup(self.box.cleanup)

    def refused(self, pattern, options=None, **config_arguments):
        """執行一次比較，確認被拒絕，而且什麼都沒啟動、沒寫出比較目錄。"""
        self.box.make_worlds()
        with self.assertRaisesRegex(SetupError, pattern):
            path = self.box.write_config(**config_arguments)
            compare.run_comparison(self.box.context(path, options))
        self.assertEqual(list(self.box.pids.iterdir()), [])
        self.assertEqual(list((self.box.root / "out").iterdir()), [])


class ConsentTest(SetupCase):
    def test_missing_record(self):
        self.box.consent(None)
        self.refused("EULA")
        self.assertEqual(list(self.box.server.iterdir()), [])

    def test_not_agreed(self):
        for text in ("eula=false\n", "#eula=true\n", "eula=true\neula=false\n", ""):
            with self.subTest(text):
                self.box.consent(text)
                self.refused("eula=true")

    def test_real_file_name_is_never_created(self):
        options = self.box.options()
        options.consent_file = guard.CONSENT_FILE
        self.refused("找不到", options=options)
        self.assertEqual(list(self.box.root.rglob(guard.CONSENT_FILE)), [])

    def test_command_line_exits_with_code_2(self):
        self.box.make_worlds()
        self.box.consent(None)
        path = self.box.write_config()
        saved = {s: signal.getsignal(s) for s in (signal.SIGINT, signal.SIGTERM)}
        try:
            self.assertEqual(cli.main(["run", str(path)], self.box.options()), 2)
        finally:
            for number, handler in saved.items():
                signal.signal(number, handler)

    def test_jvm_cannot_agree_on_the_users_behalf(self):
        for argument in ("-Dcom.mojang.eula.agree=true", "@options.txt", "-XX:VMOptionsFile=x", "-Dbench.runId=1"):
            with self.subTest(argument), self.assertRaises(SetupError):
                guard.check_jvm_args([argument])
        guard.check_jvm_args(config.default_jvm_args("G1", 4096) + config.default_jvm_args("ZGC", 5120))

    def test_java_option_variables_are_removed(self):
        with mock.patch.dict(os.environ, {"JAVA_TOOL_OPTIONS": "-Dcom.mojang.eula.agree=true", "KEPT": "1"}):
            environment = guard.child_environment()
        self.assertNotIn("JAVA_TOOL_OPTIONS", environment)
        self.assertEqual(environment["KEPT"], "1")


class ServerConfigTest(SetupCase):
    def test_refused_settings(self):
        cases = {
            "server_ip": "0.0.0.0", "online_mode": "true", "enable_rcon": "true", "view_distance": 10,
            "network_compression_threshold": 256, "level_name": "other",
            "level_type": "minecraft:normal", "generate_structures": "true", "generator_settings": '{"layers":[]}',
        }
        for key, value in cases.items():
            with self.subTest(key):
                self.box.properties(**{key: value})
                self.refused(key.replace("_", "-"))

    def test_later_duplicate_wins(self):
        self.box.properties()
        path = self.box.root / "config/server.properties"
        path.write_text(path.read_text(encoding="utf-8") + "server-ip = 0.0.0.0\n", encoding="utf-8")
        self.refused("server-ip")

    def test_properties_syntax(self):
        text = "# c\n! c\na\\u003d=1\nb : 2\nc 3\nd=x\\\n   y\nserver-ip=127.0.0.1\n"
        self.assertEqual(
            guard.parse_properties(text),
            {"a=": "1", "b": "2", "c": "3", "d": "xy", "server-ip": "127.0.0.1"},
        )

    def test_tick_threads(self):
        (self.box.root / "config/config/paper-global.yml").write_text(
            "threaded-regions:\n  threads: -1\n", encoding="utf-8"
        )
        self.refused("threads")

    def test_directory_that_is_not_dedicated(self):
        (self.box.server / "important.txt").write_text("keep", encoding="utf-8")
        self.box.make_worlds()
        root, comparison = compare.run_comparison(self.box.context(self.box.write_config()))
        self.assertEqual(comparison["runs"][0]["status"], "invalid")
        self.assertEqual((self.box.server / "important.txt").read_text(encoding="utf-8"), "keep")
        self.assertEqual(list(self.box.pids.iterdir()), [])

    def test_port_already_taken(self):
        self.box.make_worlds()
        with socket.socket() as other:
            other.bind(("127.0.0.1", self.box.port))
            other.listen()
            path = self.box.write_config(arms=2, maxAttempts=3)
            comparison = compare.run_comparison(self.box.context(path))[1]
        # 重跑也一樣，不排下一次嘗試
        self.assertEqual([r["status"] for r in comparison["runs"]], ["invalid", "planned"])
        self.assertEqual(list(self.box.pids.iterdir()), [])

    def test_only_one_runner_at_a_time(self):
        with compare.single_server_lock(self.box.root / "lock"):
            self.refused("另一個 runner")

    def test_world_must_match_the_scenario(self):
        self.box.make_worlds()
        self.box.scenario["seed"] += 1
        with self.assertRaisesRegex(SetupError, "不同的情境參數"):
            compare.run_comparison(self.box.context(self.box.write_config()))

    def test_world_archive_cannot_bring_in_other_files(self):
        for name in (f"world/{CONSENT}", "../outside", "server.properties", "world/../x"):
            with self.subTest(name):
                archive = self.box.root / "bad.zip"
                with zipfile.ZipFile(archive, "w") as bundle:
                    bundle.writestr(name, b"eula=true")
                with self.assertRaises(SetupError):
                    workspace.extract_world(archive, self.box.server, CONSENT)

    def test_config_folder_cannot_contain_the_record(self):
        (self.box.root / "config" / CONSENT).write_text("eula=true", encoding="utf-8")
        self.refused("不可以包含")

    def test_cleaning_keeps_the_record_and_downloads(self):
        workspace.claim(self.box.server, CONSENT)
        for name in ("world/a", "libraries/b", "plugins/c"):
            path = self.box.server / name
            path.parent.mkdir(exist_ok=True)
            path.write_bytes(b"x")
        workspace.clean(self.box.server, CONSENT)
        self.assertEqual(
            sorted(p.name for p in self.box.server.iterdir()), [workspace.MARKER, CONSENT, "libraries"]
        )


class ConfigTest(SetupCase):
    def load(self, **changes):
        return config.load(self.box.write_config(**changes))

    def test_example_matches_the_schema_of_a_comparison(self):
        path = self.box.write_config(arms=2, pairs=2)
        loaded = config.load(path)
        hashes = {a.arm: compare.arm_hashes(loaded, a) for a in loaded.arms}
        from datetime import datetime, timezone

        document = compare.plan(loaded, hashes, datetime.now(timezone.utc))
        self.assertEqual(contract_checks.comparison_rules(document), [])
        self.assertEqual([r["arm"] for r in document["runs"]], ["A", "B", "B", "A"])

    def test_rejected_combinations(self):
        cases = [
            ({"arms": 1, "ordering": "abba"}, "abba"),
            ({"arms": 2, "ordering": "single"}, "single"),
            ({"arms": 1, "level": "aa"}, "至少要兩個"),
            ({"name": "Bad_Name"}, "name"),
        ]
        for changes, pattern in cases:
            with self.subTest(changes), self.assertRaisesRegex(SetupError, pattern):
                self.load(**changes)

    def test_pairs_and_calibration(self):
        self.box.scenario["variants"] = [{"offsetChunks": 0}, {"offsetChunks": 5}]
        with self.assertRaisesRegex(SetupError, "倍數"):
            self.load(pairs=1)
        scenario = tiny_scenario("S3")
        write_json(self.box.root / "scenario.json", scenario)
        self.box.scenario = scenario
        with self.assertRaisesRegex(SetupError, "machineCalibrated"):
            self.load(arms=2, level="full", pairs=8)

    def test_shipped_example_is_well_formed(self):
        from helpers import RUNNER

        example = read_json(RUNNER / "config.example.json")
        self.assertIn("serverDir", example)
        guard.check_jvm_args(example["loadgen"]["command"][1:3])


if __name__ == "__main__":
    unittest.main()
