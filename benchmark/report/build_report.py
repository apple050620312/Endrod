"""讀一次比較的輸出目錄，寫出每個 run 的 summary.json、report.json 與 report.html。

用法：python build_report.py <比較目錄> [--aa <A/A 比較目錄>] [--s8 <S8 比較目錄>] [--out <輸出目錄>]
結束代碼：0 成功，2 輸入之間不可比較或讀不到。
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

sys.dont_write_bytecode = True

import analysis  # noqa: E402
import load  # noqa: E402
import render  # noqa: E402
import stats  # noqa: E402


def build(directory: Path, aa: Path | None = None, s8: Path | None = None, out: Path | None = None,
          resamples: int = stats.BOOTSTRAP_RESAMPLES) -> dict:
    loaded = load.load_comparison(directory)
    report = analysis.build_report(
        loaded,
        aa=load.load_comparison(aa) if aa else None,
        s8=load.load_comparison(s8) if s8 else None,
        resamples=resamples,
    )
    # 全部輸入都確認可比較之後才寫檔
    for run in loaded["runs"]:
        if run["summary"] is not None:
            load.write_json(run["dir"] / "summary.json", run["summary"])
    out = Path(out) if out else Path(directory) / "report"
    load.write_json(out / "report.json", report)
    load.write_text(out / "report.html", render.render(report))
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="LightCone benchmark 報表工具")
    parser.add_argument("comparison_dir", type=Path)
    parser.add_argument("--aa", type=Path, help="同一情境的 A/A 比較目錄，用來估計雜訊")
    parser.add_argument("--s8", type=Path, help="S8 比較目錄，用來確認受測 jar 的正確性")
    parser.add_argument("--out", type=Path, help="report.json 與 report.html 的目錄，預設是 <比較目錄>/report")
    args = parser.parse_args(argv)
    try:
        report = build(args.comparison_dir, args.aa, args.s8, args.out)
    except load.Incompatible as error:
        print(f"拒絕比較：{error}", file=sys.stderr)
        return 2
    for headline in report["conclusion"]["headlines"]:
        print(headline["text"])
    out = args.out or args.comparison_dir / "report"
    print(f"已寫出 {out / 'report.html'}")
    return 0


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
