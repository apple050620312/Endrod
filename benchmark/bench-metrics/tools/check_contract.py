"""用契約自己的程式檢查重播測試的輸出。先執行 `:bench-metrics:test`，再執行這個檔案。"""

import json
import shutil
import subprocess
import sys
from pathlib import Path

MODULE = Path(__file__).resolve().parents[1]
CONTRACT = MODULE.parent / "contract"
REPLAY = MODULE / "build" / "contract-check"
sys.dont_write_bytecode = True
sys.path.insert(0, str(CONTRACT))

import contract_checks as checks  # noqa: E402
import reference_metrics  # noqa: E402


def without_mspt(value):
    """契約案例只放少數 MSPT 樣本，重播則是每個 tick 一個，所以不比較這些欄位。"""
    if isinstance(value, dict):
        return {k: without_mspt(v) for k, v in value.items() if not k.startswith("mspt")}
    return [without_mspt(v) for v in value] if isinstance(value, list) else value


def differences(expected, actual, where="summary"):
    """和契約的測試相同，只比對 expected.json 有列出的欄位。"""
    if isinstance(expected, dict) and isinstance(actual, dict):
        for key in sorted(expected):
            if key not in actual:
                yield f"{where}.{key}: 缺少"
            else:
                yield from differences(expected[key], actual[key], f"{where}.{key}")
    elif isinstance(expected, list) and isinstance(actual, list) and len(expected) == len(actual):
        for i, (left, right) in enumerate(zip(expected, actual)):
            yield from differences(left, right, f"{where}[{i}]")
    elif isinstance(expected, (int, float)) and isinstance(actual, (int, float)) and not isinstance(expected, bool):
        if abs(expected - actual) > 1e-6:
            yield f"{where}: 應為 {expected}，得到 {actual}"
    elif expected != actual:
        yield f"{where}: 應為 {expected}，得到 {actual}"


def row_errors(directory: Path) -> list[str]:
    errors = []
    for name in ("players", "regions"):
        rows = checks.load_ndjson(directory / f"{name}.ndjson")
        if not rows:
            errors.append(f"{name}.ndjson 是空的")
        for i, row in enumerate(rows, 1):
            errors += [f"{name}:{i} {e}" for e in checks.leaf_errors(checks.schema_errors(f"{name}-line", row))]
    for file in sorted(directory.glob("events-*.ndjson")):
        for i, event in enumerate(checks.load_ndjson(file), 1):
            errors += [f"{file.name}:{i} {e}" for e in checks.leaf_errors(checks.schema_errors("metrics-event", event))]
    return errors


def case_errors(source: Path) -> list[str]:
    replay = REPLAY / source.name
    case = checks.load_json(source / "case.json")
    rigs = checks.load_ndjson(source / "rigs.ndjson") if (source / "rigs.ndjson").exists() else []
    actual = reference_metrics.summarize(
        case["scenarioId"], case["steps"], case["groups"],
        checks.load_ndjson(replay / "players.ndjson"), checks.load_ndjson(replay / "regions.ndjson"), rigs)
    expected = checks.load_json(source / "expected.json")
    return row_errors(replay) + list(differences(without_mspt(expected), without_mspt(actual)))


def run_dir_errors() -> list[str]:
    """把範例 run 目錄裡由這個外掛產生的檔案換成重播結果，再用 validate.py 檢查整個目錄。"""
    replay, target = REPLAY / "run-dir", REPLAY / "run-dir-merged"
    if target.exists():
        shutil.rmtree(target)
    shutil.copytree(CONTRACT / "examples" / "run-dir", target)
    for name in ("players.ndjson", "regions.ndjson"):
        shutil.copy(replay / name, target / name)
    # 指令換成重播時真正送出的，事件是外掛的原始輸出
    commands = {
        "watching": {"seq": 1, "cmd": "watch", "step": 0, "windowSeconds": 5},
        "measuring": {"seq": 2, "cmd": "measure", "step": 0, "measureStartT": 95000, "buckets": 2, "bucketMs": 5000},
        "closed": {"seq": 3, "cmd": "close"},
    }
    lines = [line for line in checks.load_ndjson(target / "control.ndjson") if line["ch"] != "metrics"]
    for event in checks.load_ndjson(replay / "events-0.ndjson"):
        if event["event"] in commands:
            lines.append({"t": event["t"], "ch": "metrics", "dir": "cmd", "msg": commands[event["event"]]})
        lines.append({"t": event["t"], "ch": "metrics", "dir": "evt", "msg": event})
    lines.sort(key=lambda line: line["t"])
    (target / "control.ndjson").write_text(
        "".join(json.dumps(line, ensure_ascii=False) + "\n" for line in lines), encoding="utf-8")
    result = subprocess.run([sys.executable, "-B", str(CONTRACT / "validate.py"), "--run-dir", str(target)],
                            capture_output=True, text=True, encoding="utf-8", errors="replace", check=False)
    return row_errors(replay) + ([] if result.returncode == 0 else [result.stdout + result.stderr])


def main() -> int:
    sys.stdout.reconfigure(encoding="utf-8")
    results = {p.name: case_errors(p) for p in sorted((CONTRACT / "metrics-cases").iterdir()) if p.is_dir()}
    results["run-dir（validate.py）"] = run_dir_errors()
    for name, errors in results.items():
        print(f"{'失敗' if errors else '通過'}  {name}")
        for error in errors[:20]:
            print(f"      {error}")
    return 1 if any(results.values()) else 0


if __name__ == "__main__":
    sys.exit(main())
