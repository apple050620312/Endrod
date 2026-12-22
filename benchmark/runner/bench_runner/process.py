"""子程序的輸入輸出。讀寫都在獨立執行緒，對方卡住時不會拖住 runner。"""

from __future__ import annotations

import queue
import subprocess
import threading
import time

MAX_LINE = 64 * 1024


def _lines(stream):
    """逐行讀取並限制單行長度，亂吐資料的程序不會把記憶體吃光。"""
    buffer = bytearray()
    skipping = False
    while chunk := stream.read1(65536):
        buffer += chunk
        while (end := buffer.find(b"\n")) >= 0:
            line = bytes(buffer[:end]).rstrip(b"\r")
            del buffer[: end + 1]
            if not skipping:
                yield line[:MAX_LINE]
            skipping = False
        if len(buffer) > MAX_LINE:
            if not skipping:
                yield bytes(buffer[:MAX_LINE])
            skipping = True
            buffer.clear()
    if buffer and not skipping:
        yield bytes(buffer).rstrip(b"\r")


class Child:
    def __init__(self, tree, on_stdout, on_stderr):
        self.tree = tree
        self.proc = tree.proc
        self._outbox: queue.Queue = queue.Queue()
        self._readers = [
            threading.Thread(target=self._read, args=(self.proc.stdout, on_stdout), daemon=True),
            threading.Thread(target=self._read, args=(self.proc.stderr, on_stderr), daemon=True),
        ]
        self._writer = threading.Thread(target=self._write, daemon=True)
        for thread in (*self._readers, self._writer):
            thread.start()

    @staticmethod
    def _read(stream, callback) -> None:
        try:
            for line in _lines(stream):
                callback(line.decode("utf-8", "replace"))
        except (OSError, ValueError):
            pass

    def _write(self) -> None:
        stdin = self.proc.stdin
        while (line := self._outbox.get()) is not None:
            try:
                stdin.write(line.encode("utf-8") + b"\n")
                stdin.flush()
            except (OSError, ValueError):
                return
        try:
            stdin.close()
        except OSError:
            pass

    def send(self, line: str) -> None:
        self._outbox.put(line)

    def close_stdin(self) -> None:
        self._outbox.put(None)

    def exited(self) -> bool:
        return self.proc.poll() is not None

    def drained(self) -> bool:
        return not any(t.is_alive() for t in self._readers)

    def cpu_seconds(self) -> float | None:
        return self.tree.cpu_seconds()

    def kill(self) -> None:
        self.tree.kill()

    def close(self) -> None:
        """結束整個程序樹並收回資源。可以重複呼叫。"""
        self.tree.kill()
        try:
            self.proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        deadline = time.monotonic() + 5
        for thread in self._readers:
            thread.join(max(0.0, deadline - time.monotonic()))
        self.close_stdin()
        self._writer.join(2)
        self.tree.close()
        for stream in (self.proc.stdout, self.proc.stderr):
            if self.drained():
                stream.close()
