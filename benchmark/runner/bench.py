"""執行入口：python benchmark/runner/bench.py <子指令> <設定檔>"""

import sys

sys.dont_write_bytecode = True

from bench_runner.cli import main  # noqa: E402

if __name__ == "__main__":
    raise SystemExit(main())
