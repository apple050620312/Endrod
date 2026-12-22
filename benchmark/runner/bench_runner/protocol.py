"""依 protocol/state-machine.json 追蹤各元件的狀態與未回覆的指令。"""

from __future__ import annotations

from dataclasses import dataclass, field


class ProtocolViolation(Exception):
    pass


@dataclass
class Pending:
    seq: int
    cmd: str
    spec: dict
    before: str
    sent_t: int
    deadline: int
    ack_deadline: int | None
    reply: dict | None = None
    error: dict | None = None
    preempted: bool = field(default=False)

    @property
    def done(self) -> bool:
        return self.reply is not None or self.error is not None


class Component:
    def __init__(self, name: str, spec: dict):
        self.name = name
        self.spec = spec
        self.state = spec["initial"]
        self.seq = 0
        self.pending: list[Pending] = []

    @property
    def live(self) -> bool:
        """已經 ready、而且還沒結束。"""
        return self.state not in ("BOOT", *self.spec["ended"])

    def _allowed(self, states) -> bool:
        return self.state in states or ("*" in states and self.live)

    def can(self, cmd: str) -> bool:
        spec = self.spec["commands"][cmd]
        if self.pending and not spec.get("preempts"):
            return False
        return self._allowed(spec["from"])

    def command(self, cmd: str, fields: dict, now: int, timeout_base: int | None, timeouts: dict) -> tuple[dict, Pending]:
        """建立指令訊息。timeout_base 是逾時起算點，None 代表送出時間。"""
        if not self.can(cmd):
            raise ProtocolViolation(f"{self.name} 在狀態 {self.state} 不能送 {cmd}")
        spec = self.spec["commands"][cmd]
        self.seq += 1
        seconds = timeouts.get(f"{self.name}.{cmd}", spec["timeoutSeconds"])
        ack = spec.get("ack")
        ack_deadline = None
        if ack:
            ack_deadline = now + int(timeouts.get(f"{self.name}.{cmd}.ack", ack["timeoutSeconds"]) * 1000)
        base = now if timeout_base is None else timeout_base
        pending = Pending(self.seq, cmd, spec, self.state, now, base + int(seconds * 1000), ack_deadline)
        for older in self.pending:
            older.preempted = True
        self.pending.append(pending)
        self.state = spec["during"]
        return {"seq": self.seq, "cmd": cmd, **fields}, pending

    def in_flight(self, msg: dict) -> bool:
        """中止指令送出時，元件可能已經發出 sample、joined 或 progress。

        它們不影響結果，狀態機也沒有定義這種交錯，寫進對話紀錄反而會讓整份紀錄不合格。
        """
        if not (self.pending and self.pending[-1].spec.get("preempts")):
            return False
        event = msg["event"]
        if event in ("sample", "joined"):
            return not self._allowed(self.spec["unsolicited"][event]["from"])
        return event == "progress"

    def handle(self, msg: dict) -> tuple[str, Pending | None]:
        """處理一則事件，回傳 (種類, 對應的指令)。不符合狀態機時丟 ProtocolViolation。"""
        event = msg["event"]
        unsolicited = self.spec["unsolicited"].get(event)
        if unsolicited:
            if not self._allowed(unsolicited["from"]):
                self._violate(f"狀態 {self.state} 不應出現 {event}")
            self.state = unsolicited["to"] or self.state
            return event, None
        pending = next((p for p in self.pending if p.seq == msg.get("seq")), None)
        if pending is None:
            self._violate(f"{event} 的 seq {msg.get('seq')} 沒有對應的指令")
        newest = pending is self.pending[-1]
        if event == "error":
            self.pending.remove(pending)
            pending.error = msg
            if newest:
                self.state = pending.before if msg["recoverable"] else "FAILED"
            return "error", pending
        if event == self.spec.get("progress", {}).get("event"):
            if self.state not in self.spec["progress"]["during"]:
                self._violate(f"狀態 {self.state} 不應出現 progress")
            return "progress", pending
        if not newest:
            latest = self.pending[-1]
            ack = pending.spec.get("ack", {}).get("event")
            if latest.spec.get("preempts") and event in (ack, pending.spec["success"]):
                # 元件在收到中止指令前就回覆了
                if event != ack:
                    self.pending.remove(pending)
                    pending.reply = msg
                return "late", pending
            self._violate(f"被中止的指令只能以 error 結束，收到 {event}")
        spec = pending.spec
        ack = spec.get("ack")
        if ack and event == ack["event"] and self.state == spec["during"]:
            self.state = ack["to"]
            pending.ack_deadline = None
            return "ack", pending
        if event == spec["success"] and (not ack or self.state == ack["to"]):
            unfinished = len(self.pending) > 1
            for other in self.pending:
                other.preempted = True
            pending.reply = msg
            self.pending.clear()
            self.state = spec["to"]
            if unfinished:
                self._violate(f"{event} 之前，被中止的指令必須先以 error 結束")
            return "success", pending
        self._violate(f"狀態 {self.state} 不應出現 {event}")

    def _violate(self, text: str):
        raise ProtocolViolation(f"{self.name}：{text}")
