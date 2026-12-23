"""原版機制差異測試：編譯外掛、準備伺服器資料夾、比對結果。用法見 README.md。

只用 Python 標準函式庫。結束代碼 0 代表全部相同，1 代表有差異或有情境沒跑完。
"""
import argparse, json, math, pathlib, re, shlex, shutil, subprocess, sys, tempfile

HERE = pathlib.Path(__file__).resolve().parent
EXPECTED = HERE / "expected"
PLUGIN = "LightConeMechanics"
REGION_SITE = re.compile(r"^region\.(\w+)\.\d[ab]$")
# 統計類的界線：四個半標準差。全部數值都正常時，誤判機率約十萬分之一
Z = 4.5


# ---------------------------------------------------------------- 紀錄檔

class Log:
    def __init__(self, path):
        self.kind = None; self.events = []; self.results = {}; self.notes = []; self.fails = []; self.end = None
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.startswith("# scene "): self.kind = line.split()[3]
            elif line.startswith("# note "): self.notes.append(line[7:])
            elif line.startswith("# fail "): self.fails.append(line[7:])
            elif line.startswith("# end "): self.end = int(line[6:])
            elif line.startswith("= "):
                key, _, value = line[2:].partition(" "); self.results[key] = value
            else:
                tick, key, value = line.split(" ", 2); self.events.append((int(tick), key, value))


def expected_name(name, log):
    """同一座機關蓋在不同地塊時共用一份標準答案，長度不同的分開。"""
    m = REGION_SITE.match(name)
    return f"region.{m[1]}.{log.end}" if m else name


def first_difference(want, got):
    """回傳（tick, 說明），完全相同時回傳 None。"""
    for i in range(max(len(want), len(got))):
        w = want[i] if i < len(want) else None
        g = got[i] if i < len(got) else None
        if w == g: continue
        tick = min(e[0] for e in (w, g) if e)
        w_tick = {k: v for t, k, v in want if t == tick}; g_tick = {k: v for t, k, v in got if t == tick}
        lines = []
        for key in sorted(set(w_tick) | set(g_tick)):
            if w_tick.get(key) != g_tick.get(key):
                lines.append(f"{key}：應為 {w_tick.get(key, '（沒有變化）')}，實際 {g_tick.get(key, '（沒有變化）')}")
        return tick, "；".join(lines[:3]) + (f"；另有 {len(lines) - 3} 項" if len(lines) > 3 else "") if lines else "同一個 tick 內的順序不同"
    return None


def problems_of(name, log, expected_dir, stats):
    """回傳這個情境的所有問題。空的代表通過。"""
    if log.end is None: return ["紀錄不完整，沒有結尾"]
    found = list(log.fails)
    if not log.events and not log.results: found.append("沒有任何紀錄")
    path = expected_dir / (expected_name(name, log) + ".log")
    if not path.is_file(): return found + [f"沒有標準答案 {path.name}"]
    want = Log(path)
    if want.kind != log.kind: found.append(f"比對方式不同：{want.kind}、{log.kind}")
    if want.end != log.end: found.append(f"執行的 tick 數不同：應為 {want.end}，實際 {log.end}")
    if want.kind == "STAT":
        for key, rule in stats[name].items():
            if key not in log.results: found.append(f"缺少 {key}"); continue
            value = float(log.results[key])
            if not abs(value - rule["mean"]) <= rule["tolerance"]:
                found.append(f"{key}：平均應為 {rule['mean']:.4g} ± {rule['tolerance']:.2g}，實際 {value:.4g}")
        return found
    if want.kind != "OUTCOME":
        diff = first_difference(want.events, log.events)
        if diff: found.append(f"第一個不同在第 {diff[0]} 個 tick，{diff[1]}")
    for key in sorted(set(want.results) | set(log.results)):
        if want.results.get(key) != log.results.get(key):
            found.append(f"結果 {key}：應為 {want.results.get(key)}，實際 {log.results.get(key)}")
    return found


def compare(actual, expected_dir, only=(), quiet=False):
    """回傳 {情境: 問題清單}。標準答案有列、實際沒有紀錄的情境算失敗。"""
    stats = json.loads((expected_dir / "stats.json").read_text(encoding="utf-8"))
    names = (expected_dir / "scenes.txt").read_text(encoding="utf-8").split()
    if only: names = [n for n in names if any(n.startswith(o) for o in only)]
    found = {}
    for name in names:
        path = actual / f"{name}.log"
        found[name] = problems_of(name, Log(path), expected_dir, stats) if path.is_file() else ["沒有紀錄，情境沒跑完或沒有執行"]
    for path in actual.glob("*.log"):
        if path.stem not in found: found[path.stem] = ["標準答案沒有這個情境"]
    if not names: found["（全部）"] = ["沒有任何情境可以比對"]
    if not quiet:
        kinds = {}
        for name, problems in found.items():
            path = actual / f"{name}.log"; kind = Log(path).kind if path.is_file() else "沒跑"
            ok, total = kinds.get(kind, (0, 0)); kinds[kind] = (ok + (not problems), total + 1)
            for p in problems: print(f"不同  {name}：{p}")
        for path in sorted(actual.glob("region.clock.*.log")):
            print(f"{path.stem}：" + "，".join(Log(path).notes))
        print("；".join(f"{k} 通過 {ok}/{total}" for k, (ok, total) in sorted(kinds.items())))
    return found


# ---------------------------------------------------------------- 標準答案

def tolerance(scene, key, values):
    """容許誤差。依據寫在 README.zh-TW.md 的「有亂數的情境」。"""
    mean = sum(values) / len(values); spread = 1 + 1 / len(values)
    if scene.startswith("drops"): sd = math.sqrt(mean * (1 - mean) / 20000 * spread)
    elif scene.startswith("crops"): sd = math.sqrt(mean / 160 * spread)
    elif scene.startswith("spawner"): sd = math.sqrt(4 * mean * spread)
    else: return max(0.35 * mean, Z * math.sqrt(sum((v - mean) ** 2 for v in values) / (len(values) - 1) * spread))
    return Z * sd


def accept(runs, target):
    """多次結果完全一致才寫入標準答案。"""
    names = [sorted(p.stem for p in run.glob("*.log")) for run in runs]
    if len(runs) < 3 or not names[0] or any(n != names[0] for n in names): sys.exit("至少要三次結果，而且情境必須相同")
    bad = 0; answers = {}; samples = {}
    for name in names[0]:
        for run in runs:
            log = Log(run / f"{name}.log")
            if log.end is None or log.fails: print(f"{run.name} {name}：{log.fails or '沒有結尾'}"); bad += 1; continue
            if log.kind == "STAT":
                for key, value in log.results.items(): samples.setdefault(name, {}).setdefault(key, []).append(float(value))
            key = expected_name(name, log); events = [] if log.kind in ("OUTCOME", "STAT") else log.events
            results = {} if log.kind == "STAT" else log.results
            old = answers.setdefault(key, (name, run.name, log, events, results))
            if old[3] != events:
                diff = first_difference(old[3], events)
                print(f"{old[1]}/{old[0]} 與 {run.name}/{name} 不一致，第 {diff[0]} 個 tick，{diff[1]}"); bad += 1
            elif old[4] != results: print(f"{old[1]}/{old[0]} 與 {run.name}/{name} 的結果不一致：{old[4]}、{results}"); bad += 1
    if bad: sys.exit(f"{bad} 個地方不一致，沒有寫入")
    # 作物蓋在區塊內外的成長速度相同，合併計算
    stats = {n: {k: {"mean": sum(v) / len(v), "tolerance": tolerance(n, k, v), "runs": v} for k, v in keys.items()} for n, keys in samples.items()}
    if target.exists(): shutil.rmtree(target)
    target.mkdir(parents=True)
    for key, (name, _, log, events, results) in answers.items():
        lines = [f"# scene {name.split('.')[1] if name.startswith('region.') else name.split('.')[0]} {log.kind}"]
        lines += [f"{t} {k} {v}" for t, k, v in events] + [f"= {k} {v}" for k, v in results.items()] + [f"# end {log.end}"]
        (target / f"{key}.log").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    (target / "scenes.txt").write_text("\n".join(names[0]) + "\n", encoding="utf-8", newline="\n")
    (target / "stats.json").write_text(json.dumps(stats, indent=1) + "\n", encoding="utf-8", newline="\n")
    print(f"{len(names[0])} 個情境在 {len(runs)} 次執行中一致，寫入 {len(answers)} 份標準答案")


# ---------------------------------------------------------------- 編譯與執行

def build(args):
    jars = []
    for entry in args.classpath:
        p = pathlib.Path(entry); jars += sorted(p.rglob("*.jar")) if p.is_dir() else [p]
    sources = sorted((HERE / "plugin/src").rglob("*.java"))
    with tempfile.TemporaryDirectory() as tmp:
        classes = pathlib.Path(tmp) / "classes"; classes.mkdir()
        options = pathlib.Path(tmp) / "options"
        quote = lambda p: '"' + pathlib.Path(p).resolve().as_posix() + '"'
        options.write_text("\n".join(["-encoding UTF-8", "-Xlint:-options", "-proc:none", "-d " + quote(classes),
            "-cp " + '"' + ";".join(pathlib.Path(j).resolve().as_posix() for j in jars).replace(";", ";" if sys.platform == "win32" else ":") + '"', *map(quote, sources)]), encoding="utf-8")
        tools = pathlib.Path(args.jdk) / "bin" if args.jdk else pathlib.Path()
        subprocess.run([str(tools / "javac"), f"@{options}"], check=True)
        shutil.copy(HERE / "plugin/plugin.yml", classes)
        out = pathlib.Path(args.output); out.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([str(tools / "jar"), "--create", "--file", str(out), "-C", str(classes), "."], check=True)
    print(f"已產生 {out}")


def prepare(server, jar, only, sabotage, fresh):
    plugins = server / "plugins"; data = plugins / PLUGIN
    if not (server / "server.properties").is_file(): sys.exit(f"{server} 不是伺服器資料夾")
    data.mkdir(parents=True, exist_ok=True); shutil.copy(jar, plugins / f"{PLUGIN}.jar")
    if (data / "out").exists(): shutil.rmtree(data / "out")
    lines = [f"only: {json.dumps(only)}", f"sabotage: {json.dumps(sabotage)}"]
    (data / "config.yml").write_text("\n".join(lines) + "\n", encoding="utf-8")
    if fresh:
        for world in server.glob("world*"):
            if world.is_dir(): shutil.rmtree(world)


def run(args):
    server = pathlib.Path(args.server).resolve(); prepare(server, args.jar, args.only, args.sabotage, args.fresh_world)
    out = server / "plugins" / PLUGIN / "out"
    code = subprocess.run(shlex.split(args.launch, posix=sys.platform != "win32")).returncode
    print(f"啟動指令的結束代碼 {code}")
    if not (out / "done.txt").is_file(): print("警告：伺服器在全部情境結束前就關閉了")
    if args.save and out.is_dir():
        save = pathlib.Path(args.save)
        if save.exists(): shutil.rmtree(save)
        shutil.copytree(out, save); out = save
    if not args.no_compare: sys.exit(any(compare(out, EXPECTED, args.only).values()))


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description="原版機制差異測試"); sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("build", help="編譯外掛"); p.add_argument("--classpath", nargs="+", required=True, help="Paper API 與相依套件的 jar 或資料夾"); p.add_argument("--jdk", help="JDK 資料夾，省略時使用 PATH"); p.add_argument("--output", required=True)
    p = sub.add_parser("run", help="準備伺服器、執行啟動指令、比對"); p.add_argument("--server", required=True); p.add_argument("--jar", required=True); p.add_argument("--launch", required=True, help="啟動伺服器並讓模擬玩家連入的指令"); p.add_argument("--save"); p.add_argument("--only", nargs="*", default=[]); p.add_argument("--sabotage", nargs="*", default=[], help="情境=破壞方式"); p.add_argument("--fresh-world", action="store_true", help="刪除伺服器資料夾內的 world*"); p.add_argument("--no-compare", action="store_true")
    p = sub.add_parser("compare", help="比對一份結果"); p.add_argument("actual"); p.add_argument("--only", nargs="*", default=[])
    p = sub.add_parser("accept", help="用三次以上的原版結果產生標準答案"); p.add_argument("runs", nargs="+")
    args = parser.parse_args()
    if args.command == "build": build(args)
    elif args.command == "run": run(args)
    elif args.command == "compare": sys.exit(any(compare(pathlib.Path(args.actual), EXPECTED, args.only).values()))
    else: accept([pathlib.Path(r) for r in args.runs], EXPECTED)


if __name__ == "__main__":
    main()
