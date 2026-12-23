"""命令列。

check        只做啟動前檢查，不啟動任何東西
build-world  製作黃金世界
run          執行一次比較

結束代碼：0 全部完成；1 有無效或失敗；2 設定或環境不符，沒有啟動；130 被中斷。
"""

from __future__ import annotations

import argparse
import signal
import sys
from pathlib import Path

from . import compare, config
from .envcheck import LIMITS
from .guard import SetupError
from .runflow import Options, preflight


def install_signals(options: Options) -> None:
    def handle(signum, frame):
        if options.stop_event.is_set():
            options.force_event.set()
            raise KeyboardInterrupt
        print("收到中斷訊號，停掉伺服器後結束；再按一次強制結束", file=sys.stderr, flush=True)
        options.stop_event.set()

    for name in ("SIGINT", "SIGTERM", "SIGBREAK"):
        if hasattr(signal, name):
            signal.signal(getattr(signal, name), handle)


def execute(context, command: str, arm: str | None = None) -> int:
    log = context.options.log
    if command == "check":
        compare.check_setup(context)
        for variant in range(len(context.config.scenario["variants"])):
            compare.load_world(context.config, variant)
        failed = preflight(context)
        for name, result in failed.items():
            log(f"{LIMITS[name][2]}：{name} 目前 {result['value']}，門檻 {result['limit']}")
        log("啟動前檢查未通過" if failed else "啟動前檢查通過")
        return 1 if failed else 0
    if command == "build-world":
        return 0 if compare.build_worlds(context, arm) else 1
    root, comparison = compare.run_comparison(context)
    done = compare.pairs_completed(comparison)
    log(f"完成 {done}/{comparison['pairs']} 對，輸出在 {root}")
    if context.options.stop_event.is_set():
        return 130
    return 0 if done == comparison["pairs"] else 1


def main(argv=None, options: Options | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(prog="bench.py", description="LightCone benchmark 執行腳本")
    parser.add_argument("command", choices=("check", "build-world", "run"))
    parser.add_argument("config", type=Path, help="測試設定檔（JSON）")
    parser.add_argument("--arm", help="build-world 用哪個 arm 的伺服器，預設第一個")
    args = parser.parse_args(argv)
    if options is None:
        options = Options(log=lambda text: print(text, flush=True))
    install_signals(options)
    try:
        return execute(compare.build_context(config.load(args.config), options), args.command, args.arm)
    except SetupError as error:
        print(f"停止：{error}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        return 130
