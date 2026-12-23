"""契約驗證的唯一入口。

不加參數：執行全部測試（schema、範例、情境檔、協定、手算案例）。
--run-dir <目錄>：檢查一次實際測試的輸出。
--scenario <檔案>／--comparison <檔案>：檢查單一檔案。
"""

from __future__ import annotations

import argparse
import sys
import unittest
from pathlib import Path

sys.dont_write_bytecode = True

import contract_checks as checks  # noqa: E402


def main() -> int:
    parser = argparse.ArgumentParser(description="LightCone benchmark 契約驗證")
    target = parser.add_mutually_exclusive_group()
    target.add_argument("--run-dir", type=Path)
    target.add_argument("--scenario", type=Path)
    target.add_argument("--comparison", type=Path)
    args = parser.parse_args()

    if args.run_dir:
        errors = checks.run_dir_errors(args.run_dir)
    elif args.scenario or args.comparison:
        name = "scenario" if args.scenario else "comparison"
        document = checks.load_json(args.scenario or args.comparison)
        errors = [f"{p} [{k}]" for p, k in checks.leaf_errors(checks.schema_errors(name, document))]
        errors = errors or (checks.scenario_rules if args.scenario else checks.comparison_rules)(document)
    else:
        suite = unittest.defaultTestLoader.discover(str(checks.ROOT / "tests"))
        return 0 if unittest.TextTestRunner(verbosity=2).run(suite).wasSuccessful() else 1

    for error in errors:
        print(error)
    print("通過" if not errors else f"共 {len(errors)} 個問題")
    return 1 if errors else 0


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
