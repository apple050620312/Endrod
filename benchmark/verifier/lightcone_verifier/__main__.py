"""用法：python -m lightcone_verifier --run-dir <run 目錄> --world <世界資料夾> [--details <檔案>]"""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path

from .findings import INCONCLUSIVE, Findings
from .rigs import check_churn, check_rigs
from .save_checks import check_entities, check_items, check_layout, expected_from_scenario, item_places
from .world import Scan, Scanner

EXIT = {"pass": 0, "fail": 1, "inconclusive": 3}
USAGE_ERROR = 2


class InputError(Exception):
    """輸入檔案不能用，無法產生 correctness.json。"""


def _reject(token: str):
    raise ValueError(f"JSON 不允許 {token}")


def load_json(path: Path) -> dict:
    try:
        return json.loads(path.read_text(encoding="utf-8"), parse_constant=_reject)
    except (OSError, ValueError) as exc:
        raise InputError(f"無法讀取 {path.name}：{exc}") from None


def load_ndjson(path: Path, may_be_cut: bool, findings: Findings) -> list[dict] | None:
    """讀不出來時回傳 None。只有 failed 的 run 可以略過被截斷的最後一行。"""
    try:
        text = path.read_text(encoding="utf-8")
        lines = text.split("\n")
        if (last := lines.pop()) and not may_be_cut:
            raise ValueError(f"最後一行沒有換行，可能被截斷：{last[:40]}")
        return [json.loads(line, parse_constant=_reject) for line in lines]
    except (OSError, ValueError) as exc:
        findings.add(INCONCLUSIVE, "input", "unreadable_input", f"無法讀取 {path.name}：{exc}", {"file": path.name})
        return None


def load_manifest(run_dir: Path, run: dict, findings: Findings) -> tuple[dict[str, int], dict[str, dict] | None]:
    """回傳應有的物品總數與實體。清單不能用時物品改用情境參數推算，實體回傳 None。"""
    items, mobs = expected_from_scenario(run["scenario"]["params"])
    path = run_dir / "manifest.json"
    if not path.is_file():
        findings.add(INCONCLUSIVE, "manifest", "no_manifest", "沒有 manifest.json，無法核對物品與實體")
        return items, None
    manifest = load_json(path)
    if manifest["runId"] != run["runId"]:
        findings.add(INCONCLUSIVE, "manifest", "wrong_manifest", f"manifest.json 屬於 {manifest['runId']}，不是這次的 {run['runId']}")
        return items, None
    listed: dict[str, int] = {}
    for row in manifest["trackedItems"]:
        if row["item"] in listed:
            raise InputError(f"manifest.json 的 {row['item']} 列了兩次")
        listed[row["item"]] = row["count"]
    entities = {row["uuid"]: row for row in manifest["trackedEntities"]}
    if len(entities) != len(manifest["trackedEntities"]):
        raise InputError("manifest.json 有重複的 UUID")
    if listed != items or len(entities) != mobs:
        findings.add(INCONCLUSIVE, "manifest", "manifest_mismatch",
                     f"manifest.json 列出 {listed} 與 {len(entities)} 隻生物，情境參數推算是 {items} 與 {mobs} 隻")
    return listed, entities


def verify(run_dir: Path, world: Path | None) -> tuple[dict, Findings, dict]:
    run = load_json(run_dir / "run.json")
    try:
        return _verify(run, run_dir, world)
    except (KeyError, TypeError, StopIteration) as exc:
        raise InputError(f"輸入檔案不符合契約：{exc!r}") from exc


def _verify(run: dict, run_dir: Path, world: Path | None) -> tuple[dict, Findings, dict]:
    findings = Findings()
    scenario = run["scenario"]["id"]
    if scenario not in ("S3", "S8"):
        raise InputError(f"情境 {scenario} 不需要正確性檢查")
    failed_run = run["validity"]["status"] == "failed"
    rigs = load_ndjson(run_dir / "rigs.ndjson", failed_run, findings)
    players = load_ndjson(run_dir / "players.ndjson", failed_run, findings)
    checks = {
        "items": None,
        "entities": None,
        "clocks": check_rigs("clock", run, rigs, players, findings),
        "hoppers": check_rigs("hopper", run, rigs, players, findings),
        "churn": None,
    }
    details: dict = {}
    if scenario == "S8":
        if world is None:
            raise InputError("S8 必須指定 --world")
        started = time.perf_counter()
        items, entities = load_manifest(run_dir, run, findings)
        scan = Scanner(world, set(items), findings).run()
        if crashed := sorted({"server_crash", "server_hang"} & set(run["validity"]["reasons"])):
            scan.readable = False
            findings.add(INCONCLUSIVE, "save", "unclean_stop", f"伺服器沒有正常停止（{'、'.join(crashed)}），存檔不能當作依據")
        if entities is not None:
            check_layout(run["scenario"]["params"], entities, scan, findings)
        checks["items"] = check_items(items, scan, findings)
        if entities is None:
            checks["entities"] = {"status": INCONCLUSIVE, "expected": expected_from_scenario(run["scenario"]["params"])[1],
                                  "found": None, "missing": [], "duplicated": [], "unexpected": []}
        else:
            checks["entities"] = check_entities(entities, scan, findings)
        if findings.any(INCONCLUSIVE, "manifest"):
            for name in ("items", "entities"):
                if checks[name]["status"] == "pass":
                    checks[name]["status"] = INCONCLUSIVE
        checks["churn"] = check_churn(run, players, findings)
        details = {"chunks": scan.chunks, "players": scan.players, "scanSeconds": round(time.perf_counter() - started, 3),
                   "itemPlaces": item_places(scan.items)}

    states = {c["status"] for c in checks.values() if c}
    status = next(s for s in ("fail", "inconclusive", "pass") if s in states)
    result = {"schemaVersion": 1, "runId": run["runId"], "scenarioId": scenario, "status": status, "checks": checks}
    return result, findings, details


def write_json(path: Path, document: dict) -> None:
    temporary = path.with_name(path.name + ".tmp")
    with open(temporary, "w", encoding="utf-8", newline="\n") as handle:
        json.dump(document, handle, ensure_ascii=False, indent=2, allow_nan=False)
        handle.write("\n")
    os.replace(temporary, path)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="lightcone_verifier", description="離線檢查存檔與計數裝置，產生 correctness.json")
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--world", type=Path, help="關閉伺服器後的世界資料夾（裡面有 level.dat），S8 必填")
    parser.add_argument("--details", type=Path, help="另存完整的問題清單與物品分布")
    args = parser.parse_args(argv)
    outputs = [args.run_dir / "correctness.json"] + ([args.details] if args.details else [])
    try:
        if args.world and any(args.world.resolve() in p.resolve().parents for p in outputs):
            raise InputError("輸出檔案不可以放在世界資料夾裡")
        result, findings, details = verify(args.run_dir, args.world)
    except InputError as exc:
        print(f"無法檢查：{exc}", file=sys.stderr)
        return USAGE_ERROR
    write_json(outputs[0], result)
    if args.details:
        write_json(args.details, {"runId": result["runId"], "status": result["status"], **details, "findings": findings.rows})
    for line in findings.text():
        print(line, file=sys.stderr)
    print(" ".join([f"整體 {result['status']}"] + [f"{name}={check['status']}" for name, check in result["checks"].items() if check]))
    return EXIT[result["status"]]


if __name__ == "__main__":
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    raise SystemExit(main())
