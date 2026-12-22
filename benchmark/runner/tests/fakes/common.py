"""假元件共用的部分。故障用 --fault=<種類>[@<元件>.<指令>] 指定。"""

import json
import os
import sys
import threading
import time
from pathlib import Path

_output = threading.Lock()


class Options:
    def __init__(self, argv):
        self.speed = 1.0
        self.faults = []
        self.pid_dir = None
        self.rest = []
        for arg in argv:
            if arg.startswith("--speed="):
                self.speed = float(arg.partition("=")[2])
            elif arg.startswith("--fault="):
                self.faults.append(arg.partition("=")[2])
            elif arg.startswith("--pid-dir="):
                self.pid_dir = Path(arg.partition("=")[2])
            else:
                self.rest.append(arg)

    def has(self, kind, target=None):
        return (kind if target is None else f"{kind}@{target}") in self.faults

    def record_pid(self, name, pid=None):
        if self.pid_dir:
            temp = self.pid_dir / f"{name}.tmp"
            temp.write_text(str(pid or os.getpid()))
            os.replace(temp, self.pid_dir / f"{name}.pid")


def emit(text):
    with _output:
        sys.stdout.write(text + "\n")
        sys.stdout.flush()


def compact(document):
    return json.dumps(document, separators=(",", ":"))


class Clock:
    def __init__(self, t0, speed):
        self.t0, self.speed = t0, speed

    def t(self):
        return max(0, int((time.time() * 1000 - self.t0) * self.speed))

    def seconds(self, t_ms):
        return max(0.0, t_ms / 1000 / self.speed)


def append(path, rows):
    with open(path, "ab") as handle:
        for row in rows:
            handle.write(compact(row).encode() + b"\n")
