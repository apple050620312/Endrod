#!/usr/bin/env python3
"""外掛相容性差異測試：編譯測試外掛、在伺服器上執行、比對結果。用法見 README.md。"""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
PLUGIN = HERE / "plugin"
BUILD = HERE / "build"
EXPECTED = HERE / "expected" / "paper-26.3.json"
ENGLISH = HERE / "scenarios.en.json"
FORMAT = 1
BOTS = 16
VICTIMS = ["VictimTasks", "VictimCycle"]
LATE_VICTIM = "VictimLate"
STDIN_COMMAND = "compatmark one two"
# 編譯 Paper API 需要的函式庫，檔名開頭相符即可
LIBRARIES = ["adventure-api-", "adventure-key-", "adventure-text-serializer-plain-", "adventure-text-serializer-legacy-",
             "adventure-text-minimessage-", "adventure-text-logger-slf4j-", "brigadier-", "bungeecord-chat-", "annotations-",
             "jspecify-", "gson-", "guava-", "joml-", "slf4j-api-"]

SAME, DIFFERENT, EXCEPTION, TIMEOUT, MISSING = "相同", "不同", "例外", "逾時", "沒跑到"


class Problem(Exception):
    """使用方式或輸入檔有問題，無法得出結論。"""


# ---- 編譯 ----

def source_files():
    return sorted(p for p in PLUGIN.rglob("*") if p.is_file())


def suite_hash():
    """原始碼的雜湊。標準答案和結果必須來自同一版情境，否則比對沒有意義。"""
    digest = hashlib.sha256()
    for path in source_files():
        digest.update(path.relative_to(PLUGIN).as_posix().encode() + b"\0")
        digest.update(path.read_bytes().replace(b"\r\n", b"\n") + b"\0")
    return digest.hexdigest()[:16]


def find_libraries(folder):
    found = []
    jars = sorted(Path(folder).rglob("*.jar"))
    for prefix in LIBRARIES:
        match = [j for j in jars if j.name.startswith(prefix) and "sources" not in j.name]
        if not match:
            raise Problem(f"在 {folder} 找不到 {prefix}*.jar")
        found.append(match[-1])
    return found


def write_jar(target, classes, extra):
    """固定時間與順序，相同原始碼會得到相同的檔案。"""
    entries = {p.relative_to(classes).as_posix(): p.read_bytes() for p in classes.rglob("*.class")} if classes else {}
    entries.update(extra)
    target.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as jar:
        for name in sorted(entries):
            jar.writestr(zipfile.ZipInfo(name, (2020, 1, 1, 0, 0, 0)), entries[name])


def compile_java(javac, classpath, sources, out):
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    options = BUILD / "javac.txt"
    lines = ["-nowarn", "-proc:none", "-encoding", "UTF-8", "--release", "25", "-d", out, "-cp", os.pathsep.join(map(str, classpath)), *sources]
    options.write_text("\n".join('"' + str(x).replace("\\", "/") + '"' for x in lines), encoding="utf-8")
    result = subprocess.run([javac, f"@{options}"], capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode:
        raise Problem("編譯失敗\n" + result.stderr)


def build(args):
    BUILD.mkdir(exist_ok=True)
    classpath = [Path(args.api).resolve(), *find_libraries(args.libs)]
    classes = BUILD / "classes"
    parts = {name: sorted((PLUGIN / name).rglob("*.java")) for name in ("helper", "victim", "suite")}
    compile_java(args.javac, classpath, parts["helper"], classes / "helper")
    compile_java(args.javac, classpath, parts["victim"], classes / "victim")
    compile_java(args.javac, [*classpath, classes / "helper"], parts["suite"], classes / "suite")

    jars = BUILD / "jars"
    shutil.rmtree(jars, ignore_errors=True)
    read = lambda name: (PLUGIN / name).read_bytes().replace(b"\r\n", b"\n")
    write_jar(jars / "CompatHelper.jar", classes / "helper", {"plugin.yml": read("helper/plugin.yml")})
    write_jar(jars / "CompatSuite.jar", classes / "suite", {
        "plugin.yml": read("suite/plugin.yml"), "config.yml": read("suite/config.yml"), "notice.txt": read("suite/notice.txt"),
        "suite-hash.txt": suite_hash().encode()})
    template = read("victim/plugin.yml.in").decode()
    for name in [*VICTIMS, LATE_VICTIM]:
        folder = jars / "late" if name == LATE_VICTIM else jars
        text = template.replace("@NAME@", name).replace("@LOWER@", name.lower())
        write_jar(folder / f"{name}.jar", classes / "victim", {"plugin.yml": text.encode()})

    # 說明文字和情境寫在同一處，由編譯好的類別列出
    java = Path(args.javac).with_name("java" + Path(args.javac).suffix) if Path(args.javac).parent != Path(".") else "java"
    listing = subprocess.run([str(java), "-cp", os.pathsep.join(map(str, [*classpath, classes / "helper", classes / "suite"])), "lightcone.compat.Catalog"],
                             capture_output=True, text=True, encoding="utf-8", errors="replace")
    if listing.returncode:
        raise Problem("無法列出情境\n" + listing.stderr)
    about = dict(line.split("\t", 1) for line in listing.stdout.splitlines() if "\t" in line)
    (BUILD / "scenarios.json").write_text(json.dumps(about, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    print(f"編譯完成：{len(about)} 個情境，版本 {suite_hash()}，輸出在 {jars.relative_to(HERE)}")


# ---- 執行 ----

def clean_server(server):
    """每次都從全新的世界開始。只刪除測試會產生的資料夾。"""
    if not (server / "server.properties").is_file():
        raise Problem(f"{server} 不是伺服器資料夾")
    for path in server.iterdir():
        if path.is_dir() and not path.is_symlink() and re.fullmatch(r"world(_nether|_the_end)?|compat_[a-z]+", path.name):
            shutil.rmtree(path)
    for name in ["CompatSuite", "CompatHelper", *VICTIMS, LATE_VICTIM]:
        shutil.rmtree(server / "plugins" / name, ignore_errors=True)
        (server / "plugins" / f"{name}.jar").unlink(missing_ok=True)


def install(server, only, chaos):
    jars = BUILD / "jars"
    if not (jars / "CompatSuite.jar").is_file():
        raise Problem("還沒有編譯，請先執行 build")
    with zipfile.ZipFile(jars / "CompatSuite.jar") as jar:
        if jar.read("suite-hash.txt").decode() != suite_hash():
            raise Problem("原始碼在編譯後改過，請重新執行 build")
    plugins = server / "plugins"
    plugins.mkdir(exist_ok=True)
    for jar in jars.glob("*.jar"):
        shutil.copyfile(jar, plugins / jar.name)
    data = plugins / "CompatSuite"
    (data / "late").mkdir(parents=True)
    shutil.copyfile(jars / "late" / f"{LATE_VICTIM}.jar", data / "late" / f"{LATE_VICTIM}.jar")
    escaped = only.replace("\\", "\\\\")
    (data / "suite.properties").write_text(f"bots={BOTS}\nonly={escaped}\nchaos={'true' if chaos else 'false'}\n", encoding="utf-8")


def run(args):
    server = Path(args.server).resolve()
    if not args.launch:
        raise Problem("請在 -- 之後寫出啟動指令")
    out = Path(args.out).resolve() if args.out else BUILD / "results"
    out.mkdir(parents=True, exist_ok=True)
    fill = {"{server}": str(server), "{bots}": str(BOTS), "{seconds}": str(args.seconds), "{command}": STDIN_COMMAND}
    command = [fill.get(part, part) for part in args.launch]
    for number in range(1, args.runs + 1):
        clean_server(server)
        install(server, args.only, args.chaos)
        name = f"{args.label}-{number}"
        target = out / f"{name}.jsonl"
        target.unlink(missing_ok=True)
        with open(out / f"{name}.launch.log", "w", encoding="utf-8") as log:
            code = subprocess.run(command, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT).returncode
        produced = server / "plugins" / "CompatSuite" / "results.jsonl"
        if produced.is_file():
            shutil.copyfile(produced, target)
        else:
            target.write_text("", encoding="utf-8")
        ran = sum('"type":"result"' in line for line in target.read_text(encoding="utf-8").splitlines())
        print(f"{name}：啟動程式結束代碼 {code}，寫出 {ran} 個結果 -> {target}", flush=True)


# ---- 讀取與比對 ----

class Run:
    def __init__(self, path):
        self.path = Path(path)
        self.plan = None
        self.finished = False
        self.setup_error = None
        self.setup_ok = False
        self.started = set()
        self.results = {}
        self.duplicated = set()
        self.broken_lines = 0
        for line in self.path.read_text(encoding="utf-8").splitlines():
            try:
                entry = json.loads(line)
                kind = entry["type"]
            except (ValueError, KeyError, TypeError):
                self.broken_lines += 1
                continue
            if kind == "plan":
                self.plan = entry
            elif kind == "setup":
                self.setup_ok = bool(entry["ok"])
                if not entry["ok"]:
                    self.setup_error = entry.get("error") or "不明原因"
                elif entry.get("warnings"):
                    self.setup_error = "；".join(entry["warnings"])
            elif kind == "start":
                self.started.add(entry["id"])
            elif kind == "result":
                if entry["id"] in self.results:
                    self.duplicated.add(entry["id"])
                self.results[entry["id"]] = entry
            elif kind == "end":
                self.finished = True


def exact(value):
    """Python 認為 1 == True，所以轉成文字再比。"""
    return json.dumps(value, ensure_ascii=False, sort_keys=True)


def judge(identifier, wanted, run):
    """回傳（分類, 說明清單）。只有完全符合才是相同。"""
    if identifier in run.duplicated:
        return DIFFERENT, ["同一個情境寫了兩次結果"]
    got = run.results.get(identifier)
    if got is None:
        return MISSING, ["開始後沒有結果，伺服器可能在這裡停止"] if identifier in run.started else []
    if got.get("status") == "timeout":
        return TIMEOUT, [got.get("error") or ""]
    if got.get("status") != "ok":
        return EXCEPTION, [got.get("error") or f"狀態是 {got.get('status')}"]
    values, invariants = got.get("values") or {}, got.get("invariants") or {}
    if not values and not invariants:
        return MISSING, ["沒有輸出任何值"]
    notes = []
    for key in sorted(wanted["values"].keys() | values.keys()):
        if key not in values:
            notes.append(f"{key}：缺少，應為 {exact(wanted['values'][key])}")
        elif key not in wanted["values"]:
            notes.append(f"{key}：標準答案沒有這一項，得到 {exact(values[key])}")
        elif exact(values[key]) != exact(wanted["values"][key]):
            notes.append(f"{key}：應為 {exact(wanted['values'][key])}，得到 {exact(values[key])}")
    for key in sorted(set(wanted["invariants"]) | invariants.keys()):
        if key not in invariants:
            notes.append(f"條件 {key}：沒有檢查")
        elif key not in wanted["invariants"]:
            notes.append(f"條件 {key}：標準答案沒有這一項")
        elif invariants[key] is not True:
            notes.append(f"條件 {key}：不成立")
    return (DIFFERENT, notes) if notes else (SAME, [])


def load_expected(path):
    try:
        expected = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError) as e:
        raise Problem(f"無法讀取標準答案：{e}")
    if expected.get("format") != FORMAT or not expected.get("scenarios"):
        raise Problem("標準答案是空的或格式不符")
    return expected


def compare_run(expected, run, only=""):
    """回傳（每個情境的判定, 整體問題）。"""
    wanted = {k: v for k, v in expected["scenarios"].items() if re.search(only, k)}
    if not wanted:
        raise Problem("沒有任何情境符合 --only")
    verdicts = {k: judge(k, v, run) for k, v in wanted.items()}
    problems = []
    if run.plan is None:
        problems.append("結果檔沒有開頭資料，測試外掛可能沒有啟用")
    else:
        if run.plan.get("format") != FORMAT or run.plan.get("suite") != expected["suite"]:
            problems.append(f"情境版本不同：標準答案 {expected['suite']}，結果 {run.plan.get('suite')}")
        if run.plan.get("chaos"):
            problems.append("這是自我測試模式的結果，不能用來判定相容性")
        if set(run.plan.get("scenarios", [])) != set(expected["scenarios"]):
            problems.append("外掛內的情境清單和標準答案不同")
    if run.setup_error:
        problems.append(f"環境布置失敗：{run.setup_error}")
    elif not run.setup_ok:
        problems.append("沒有環境布置的結果")
    if not run.finished:
        problems.append("沒有執行到最後")
    if run.broken_lines:
        problems.append(f"有 {run.broken_lines} 行無法解析")
    extra = sorted(set(run.results) - set(expected["scenarios"]))
    if extra:
        problems.append("標準答案沒有的情境：" + "、".join(extra))
    return verdicts, problems


def compare(args):
    expected = load_expected(args.expected)
    failed = False
    for path in args.results:
        run = Run(path)
        verdicts, problems = compare_run(expected, run, args.only)
        print(f"\n== {run.path.name}（{(run.plan or {}).get('server', '未知')} {(run.plan or {}).get('version', '')}）")
        groups = {}
        for identifier, (verdict, _) in verdicts.items():
            groups.setdefault(identifier.split(".")[0], []).append(verdict)
        print(f"{'分類':<8}" + "".join(f"{x:>6}" for x in (SAME, DIFFERENT, EXCEPTION, TIMEOUT, MISSING)))
        for group, list_ in groups.items():
            print(f"{group:<10}" + "".join(f"{list_.count(x):>8}" for x in (SAME, DIFFERENT, EXCEPTION, TIMEOUT, MISSING)))
        for identifier, (verdict, notes) in verdicts.items():
            if verdict != SAME:
                print(f"[{verdict}] {identifier}" + "".join(f"\n    {n[:600]}" for n in notes))
        for problem in problems:
            print(f"[整體] {problem}")
        same = sum(v == SAME for v, _ in verdicts.values())
        good = same == len(verdicts) and not problems
        failed |= not good
        print(f"{'通過' if good else '未通過'}：{len(verdicts)} 個情境中 {same} 個相同")
        if args.json:
            Path(args.json).write_text(json.dumps({"pass": good, "problems": problems, "scenarios": {k: {"verdict": v, "notes": n} for k, (v, n) in verdicts.items()}},
                                                  ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    if failed:
        return 1
    if args.only:
        print("只比對了部分情境，不能當作完整通過")
        return 3
    return 0


# ---- 合併分批結果 ----

def merge(args):
    """把同一次測試分批執行的結果合成一份。缺少的情境維持缺少，重複而且內容不同的會被判為不同。"""
    def read(path):
        for line in Path(path).read_text(encoding="utf-8").splitlines():
            try:
                yield json.loads(line)
            except ValueError:
                yield {"type": "broken"}

    entries = [list(read(p)) for p in args.results]
    plans = [next((e for e in batch if e.get("type") == "plan"), None) for batch in entries]
    if None in plans:
        raise Problem("有一批沒有開頭資料，測試外掛可能沒有啟用：" + "、".join(str(p) for p, plan in zip(args.results, plans) if plan is None))
    if len({exact([p.get(k) for k in ("format", "suite", "server", "version", "chaos", "scenarios")]) for p in plans}) > 1:
        raise Problem("各批的伺服器、情境版本或模式不同，不能合併")
    setups = [e for batch in entries for e in batch if e.get("type") == "setup"]
    bad = [e for e in setups if not e["ok"]]
    merged = [{**plans[0], "only": "", "batches": len(plans)}]
    if len(setups) == len(plans):
        merged.append(bad[0] if bad else {"type": "setup", "ok": True, "warnings": [w for e in setups for w in e.get("warnings", [])]})
    seen = set()
    for batch in entries:
        for entry in batch:
            if entry.get("type") not in ("start", "result"):
                continue
            # 不受 --only 影響的情境每一批都有，內容相同時只留一份
            key = exact({k: v for k, v in entry.items() if k != "info"})
            if key not in seen:
                seen.add(key)
                merged.append(entry)
    # 每一批都要跑到最後，外掛也要正常停用
    if all({"end", "disable"} <= {e.get("type") for e in batch} and {"type": "broken"} not in batch for batch in entries):
        merged.append({"type": "end", "ran": sum(e["ran"] for batch in entries for e in batch if e.get("type") == "end")})
    Path(args.out).write_text("".join(json.dumps(e, ensure_ascii=False) + "\n" for e in merged), encoding="utf-8", newline="\n")
    print(f"合併 {len(plans)} 批，共 {len({e['id'] for e in merged if e['type'] == 'result'})} / {len(plans[0]['scenarios'])} 個情境 -> {args.out}")
    return 0


# ---- 標準答案 ----

def golden(args):
    """多次執行的結果完全一致才寫出標準答案。"""
    if len(args.results) < 3:
        raise Problem("至少需要三次執行結果")
    runs = [Run(p) for p in args.results]
    errors = []
    first = runs[0]
    if first.plan is None:
        raise Problem("第一份結果沒有開頭資料")
    scenarios = {}
    for run in runs:
        name = run.path.name
        if run.plan is None or run.plan["scenarios"] != first.plan["scenarios"] or run.plan["suite"] != first.plan["suite"]:
            errors.append(f"{name}：情境清單或版本不同")
        elif run.plan["suite"] != suite_hash():
            errors.append(f"{name}：不是目前原始碼跑出來的結果")
        if (run.plan or {}).get("server") != "Paper" or (run.plan or {}).get("chaos") or (run.plan or {}).get("only"):
            errors.append(f"{name}：標準答案只能來自 Paper 的完整執行")
        if run.setup_error or not run.setup_ok or not run.finished or run.broken_lines or run.duplicated:
            errors.append(f"{name}：沒有完整執行")
    for identifier in first.plan["scenarios"]:
        shown = []
        for run in runs:
            got = run.results.get(identifier)
            if got is None or got["status"] != "ok":
                errors.append(f"{run.path.name} {identifier}：{'沒跑到' if got is None else got['status'] + ' ' + str(got.get('error'))[:300]}")
                continue
            if "cleanup_error" in got["info"]:
                errors.append(f"{run.path.name} {identifier}：收尾失敗 {got['info']['cleanup_error']}")
            bad = [k for k, v in got["invariants"].items() if v is not True]
            if bad:
                errors.append(f"{run.path.name} {identifier}：條件不成立 {bad}")
            if not got["values"] and not got["invariants"]:
                errors.append(f"{run.path.name} {identifier}：沒有輸出任何值")
            shown.append((got["values"], sorted(got["invariants"])))
        if len({exact(s) for s in shown}) > 1:
            errors.append(f"{identifier}：各次結果不同\n" + "\n".join("    " + exact(s) for s in shown))
        elif shown:
            scenarios[identifier] = {"values": shown[0][0], "invariants": shown[0][1]}
    for error in errors:
        print(error)
    if errors:
        print(f"{len(errors)} 個問題，沒有寫出標準答案")
        return 1
    result = {"format": FORMAT, "suite": first.plan["suite"], "server": first.plan["server"], "version": first.plan["version"],
              "runs": len(runs), "scenarios": scenarios}
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(runs)} 次結果完全一致，寫出 {len(scenarios)} 個情境的標準答案")
    return 0


# SCENARIOS 的兩種語言：標題、切換按鈕、開頭說明、表頭、分類名稱的格式、條件的分隔符號
PAGES = {
    "SCENARIOS.md": {
        "head": ["# Scenario descriptions", "", "<kbd><b>English</b></kbd> [<kbd>繁體中文</kbd>](SCENARIOS.zh-TW.md)", "",
                 "This file is generated by `run.py docs`; do not edit it by hand. The descriptions are written where the scenarios are registered in `plugin/suite`, and their English text is in `scenarios.en.json`.", "",
                 'The items listed under "Condition-only items" are not fixed by nature, so the comparison only requires the condition to hold; all other values must be exactly equal to the expected results.', ""],
        "columns": "| Id | Description | Condition-only items |", "heading": "## {} ({})", "separator": ", ",
        "titles": {"sched": "Scheduling", "event": "Events", "shared": "Shared state", "cross": "Cross-region access", "tp": "Teleporting",
                   "cmd": "Commands", "life": "Enable, join and shutdown", "api": "Server API", "lock": "Locks and waiting"}},
    "SCENARIOS.zh-TW.md": {
        "head": ["# 情境說明", "", "[<kbd>English</kbd>](SCENARIOS.md) <kbd><b>繁體中文</b></kbd>", "",
                 "這份檔案由 `run.py docs` 產生，不要手動修改。說明文字寫在 `plugin/suite` 的情境註冊處。", "",
                 "「只檢查條件」列出的項目本來就不固定，比對時只要求條件成立；其餘的值必須和標準答案完全相同。", ""],
        "columns": "| 代號 | 說明 | 只檢查條件 |", "heading": "## {}（{}）", "separator": "、",
        "titles": {"sched": "排程", "event": "事件", "shared": "共享狀態", "cross": "跨區存取", "tp": "傳送",
                   "cmd": "指令", "life": "啟用、加入與關閉", "api": "伺服器 API", "lock": "鎖與等待"}},
}


def docs(args):
    """由情境說明與標準答案產生 SCENARIOS.md（英文）與 SCENARIOS.zh-TW.md。"""
    listing = BUILD / "scenarios.json"
    if not listing.is_file():
        raise Problem("還沒有編譯，請先執行 build")
    about = json.loads(listing.read_text(encoding="utf-8"))
    english = json.loads(ENGLISH.read_text(encoding="utf-8"))
    missing = [i for i in about if not english.get(i)]
    extra = [i for i in english if i not in about]
    if missing or extra:
        raise Problem(f"{ENGLISH.name} 和情境清單對不上。缺少：{'、'.join(missing) or '無'}；多出：{'、'.join(extra) or '無'}")
    expected = load_expected(EXPECTED)["scenarios"]
    for name, page in PAGES.items():
        text = english if name == "SCENARIOS.md" else about
        lines = list(page["head"])
        for group, title in page["titles"].items():
            ids = [i for i in about if i.split(".")[0] == group]
            lines += [page["heading"].format(title, len(ids)), "", page["columns"], "| --- | --- | --- |"]
            for i in ids:
                conditions = page["separator"].join(f"`{x}`" for x in expected.get(i, {}).get("invariants", []))
                lines.append(f"| `{i}` | {text[i]} | {conditions} |")
            lines.append("")
        (HERE / name).write_text("\n".join(lines).rstrip() + "\n", encoding="utf-8", newline="\n")
    print(f"寫出 {'、'.join(PAGES)}，{len(about)} 個情境")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    p = sub.add_parser("build", help="用 javac 編譯測試外掛")
    p.add_argument("--api", required=True, help="paper-api 的 jar")
    p.add_argument("--libs", required=True, help="從這個資料夾尋找 Paper API 需要的函式庫，可以是 Gradle 快取")
    p.add_argument("--javac", default="javac")
    p = sub.add_parser("run", help="在準備好的伺服器資料夾執行；啟動指令寫在 -- 之後")
    p.add_argument("--server", required=True)
    p.add_argument("--label", required=True, help="結果檔名開頭")
    p.add_argument("--runs", type=int, default=1)
    p.add_argument("--seconds", type=int, default=300, help="模擬玩家停留的秒數")
    p.add_argument("--only", default="", help="只執行代號符合這個正規表示式的情境")
    p.add_argument("--chaos", action="store_true", help="自我測試：故意不排隊，確認並行情境抓得到錯誤")
    p.add_argument("--out")
    p.add_argument("launch", nargs=argparse.REMAINDER)
    p = sub.add_parser("compare", help="和標準答案比對")
    p.add_argument("results", nargs="+")
    p.add_argument("--expected", default=str(EXPECTED))
    p.add_argument("--only", default="")
    p.add_argument("--json", help="另外寫出 JSON 結果")
    p = sub.add_parser("merge", help="合併用 --only 分批執行的結果")
    p.add_argument("results", nargs="+")
    p.add_argument("--out", required=True)
    p = sub.add_parser("golden", help="由三次以上的 Paper 結果產生標準答案")
    p.add_argument("results", nargs="+")
    p.add_argument("--out", default=str(EXPECTED))
    sub.add_parser("docs", help="產生 SCENARIOS.md 與 SCENARIOS.zh-TW.md")
    args = parser.parse_args()
    if args.action == "run" and args.launch[:1] == ["--"]:
        args.launch = args.launch[1:]
    try:
        return {"build": build, "run": run, "compare": compare, "merge": merge, "golden": golden, "docs": docs}[args.action](args) or 0
    except Problem as e:
        print(f"錯誤：{e}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
