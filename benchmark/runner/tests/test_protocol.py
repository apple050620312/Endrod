"""狀態機：每個指令的每條路徑，以及契約附的對話範例。"""

import unittest

from helpers import CONTRACT, contract, read_ndjson
from bench_runner.protocol import Component, ProtocolViolation

MACHINE = contract.state_machine()["components"]
TRANSCRIPTS = CONTRACT / "examples" / "transcripts"


def states_of(spec):
    states = {spec["initial"], "FAILED", *spec["ended"]}
    for command in spec["commands"].values():
        states.update({command["during"], command["to"]})
        if "ack" in command:
            states.add(command["ack"]["to"])
    states.update(u["to"] for u in spec["unsolicited"].values() if u["to"])
    return states


def component(name, state):
    made = Component(name, MACHINE[name])
    made.state = state
    return made


def source_state(spec, command):
    states = command["from"]
    return next(s for s in sorted(states_of(spec)) if s not in ("BOOT", *spec["ended"])) if "*" in states else states[0]


class EveryCommandTest(unittest.TestCase):
    def each(self):
        for name, spec in MACHINE.items():
            for cmd, command in spec["commands"].items():
                with self.subTest(component=name, cmd=cmd):
                    yield name, spec, cmd, command

    def send(self, name, spec, cmd, command):
        made = component(name, source_state(spec, command))
        msg, pending = made.command(cmd, {}, 1000, None, {})
        self.assertEqual((made.state, msg["seq"]), (command["during"], 1))
        return made, pending

    def test_allowed_states(self):
        for name, spec, cmd, command in self.each():
            for state in states_of(spec):
                allowed = state in command["from"] or (
                    "*" in command["from"] and state not in ("BOOT", *spec["ended"])
                )
                self.assertEqual(component(name, state).can(cmd), allowed, state)
                if not allowed:
                    with self.assertRaises(ProtocolViolation):
                        component(name, state).command(cmd, {}, 0, None, {})

    def test_success(self):
        for name, spec, cmd, command in self.each():
            made, pending = self.send(name, spec, cmd, command)
            self.assertEqual(pending.deadline, 1000 + command["timeoutSeconds"] * 1000)
            if ack := command.get("ack"):
                with self.assertRaises(ProtocolViolation):
                    component(name, made.state).handle({"event": command["success"], "seq": 1})
                self.assertEqual(pending.ack_deadline, 1000 + ack["timeoutSeconds"] * 1000)
                self.assertEqual(made.handle({"event": ack["event"], "seq": 1})[0], "ack")
                self.assertEqual((made.state, pending.ack_deadline), (ack["to"], None))
            self.assertEqual(made.handle({"event": command["success"], "seq": 1}), ("success", pending))
            self.assertEqual((made.state, made.pending), (command["to"], []))

    def test_recoverable_error_returns_to_previous_state(self):
        for name, spec, cmd, command in self.each():
            made, pending = self.send(name, spec, cmd, command)
            made.handle({"event": "error", "seq": 1, "recoverable": True})
            self.assertEqual(made.state, pending.before)

    def test_unrecoverable_error_fails_the_component(self):
        for name, spec, cmd, command in self.each():
            made, _ = self.send(name, spec, cmd, command)
            made.handle({"event": "error", "seq": 1, "recoverable": False})
            self.assertEqual(made.state, "FAILED")

    def test_fatal_leaves_only_preempting_commands(self):
        for name, spec, cmd, command in self.each():
            made, _ = self.send(name, spec, cmd, command)
            made.handle({"event": "fatal"})
            self.assertEqual(made.state, "FAILED")
            made.pending.clear()
            for other, definition in spec["commands"].items():
                self.assertEqual(made.can(other), bool(definition.get("preempts")), other)

    def test_wrong_seq_and_unexpected_event(self):
        for name, spec, cmd, command in self.each():
            made, _ = self.send(name, spec, cmd, command)
            with self.assertRaises(ProtocolViolation):
                made.handle({"event": command["success"], "seq": 9})
            with self.assertRaises(ProtocolViolation):
                made.handle({"event": "ready"})

    def test_timeout_base_and_override(self):
        made = component("metrics", "WATCHING")
        _, pending = made.command("measure", {}, 1000, 50000, {"metrics.measure": 2, "metrics.measure.ack": 1})
        self.assertEqual((pending.deadline, pending.ack_deadline), (52000, 2000))


class PreemptTest(unittest.TestCase):
    def measuring(self):
        made = component("scenario", "CHECKED")
        _, measure = made.command("measure", {}, 0, None, {})
        made.handle({"event": "measuring", "seq": 1})
        _, abort = made.command("abort", {}, 0, None, {})
        return made, measure, abort

    def test_interrupted_command_ends_with_error(self):
        made, measure, abort = self.measuring()
        self.assertTrue(measure.preempted)
        made.handle({"event": "error", "seq": 1, "code": "aborted", "recoverable": True})
        made.handle({"event": "aborted", "seq": 2})
        self.assertEqual((made.state, made.pending), ("ABORTED", []))

    def test_reply_already_on_its_way_is_not_a_violation(self):
        made, measure, abort = self.measuring()
        self.assertEqual(made.handle({"event": "measured", "seq": 1})[0], "late")
        made.handle({"event": "aborted", "seq": 2})
        self.assertEqual(made.state, "ABORTED")

    def test_success_before_the_interrupted_command_ends(self):
        made, _, _ = self.measuring()
        with self.assertRaises(ProtocolViolation):
            made.handle({"event": "aborted", "seq": 2})

    def test_messages_in_flight_while_stopping(self):
        metrics = component("metrics", "WATCHING")
        self.assertFalse(metrics.in_flight({"event": "sample"}))
        metrics.command("close", {}, 0, None, {})
        self.assertTrue(metrics.in_flight({"event": "sample"}))
        loadgen = component("loadgen", "READY")
        loadgen.command("join", {}, 0, None, {})
        self.assertFalse(loadgen.in_flight({"event": "joined"}))
        loadgen.command("quit", {}, 0, None, {})
        self.assertTrue(loadgen.in_flight({"event": "joined"}))
        self.assertFalse(loadgen.in_flight({"event": "player_left"}))
        scenario = component("scenario", "PREPARED")
        scenario.command("step", {}, 0, None, {})
        self.assertFalse(scenario.in_flight({"event": "progress"}))
        scenario.command("abort", {}, 0, None, {})
        self.assertTrue(scenario.in_flight({"event": "progress"}))


class TranscriptTest(unittest.TestCase):
    def replay(self, path):
        components = {name: Component(name, spec) for name, spec in MACHINE.items()}
        for line in read_ndjson(path):
            target, msg = components[line["ch"]], line["msg"]
            if line["dir"] == "cmd":
                fields = {k: v for k, v in msg.items() if k not in ("seq", "cmd")}
                sent, _ = target.command(msg["cmd"], fields, line["t"], None, {})
                self.assertEqual(sent, msg)
            else:
                self.assertFalse(target.in_flight(msg))
                target.handle(msg)
        return components

    def test_valid_examples(self):
        paths = sorted(TRANSCRIPTS.glob("valid-*.ndjson"))
        self.assertTrue(paths)
        for path in paths:
            with self.subTest(path.name):
                for target in self.replay(path).values():
                    self.assertEqual(target.pending, [])

    def test_invalid_examples(self):
        for name in ("invalid-busy", "invalid-measure-without-check"):
            with self.subTest(name), self.assertRaises(ProtocolViolation):
                self.replay(TRANSCRIPTS / f"{name}.ndjson")


if __name__ == "__main__":
    unittest.main()
