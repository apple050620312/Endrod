"""平行執行整套測試。

python benchmark/runner/tests/run_all.py

每個測試類別一個程序。各測試用自己的資料夾、port 與鎖檔，彼此不影響。
"""

import subprocess
import sys
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

TESTS = Path(__file__).resolve().parent


def classes(suite):
    for item in suite:
        if isinstance(item, unittest.TestSuite):
            yield from classes(item)
        else:
            yield f"{type(item).__module__}.{type(item).__qualname__}"


def main() -> int:
    sys.dont_write_bytecode = True
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    started = time.monotonic()
    names = list(dict.fromkeys(classes(unittest.defaultTestLoader.discover(str(TESTS)))))

    def run(name):
        result = subprocess.run(
            [sys.executable, "-B", "-X", "utf8", "-m", "unittest", "-v", name], cwd=TESTS, capture_output=True
        )
        return name, result.returncode, result.stderr.decode("utf-8", "replace")

    failed, count = [], 0
    with ThreadPoolExecutor(max_workers=4) as pool:
        for name, code, output in pool.map(run, names):
            for line in output.splitlines():
                if line.startswith("Ran "):
                    count += int(line.split()[1])
            if code:
                failed.append(name)
                print(output)
            else:
                for line in output.splitlines():
                    if "週期計數" in line:
                        print(line)
    print(f"{count} 個測試，{time.monotonic() - started:.1f} 秒，", end="")
    print("失敗：" + "、".join(failed) if failed else "全部通過")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
