"""在 Linux 主機上跑一場：啟動伺服器與假玩家，依契約的協定指揮量測，結果寫進伺服器資料夾的 out/。

用法：在準備好的伺服器資料夾裡執行 python3 inside.py <設定 json>。只用標準函式庫。
設定的 mode：
  build-load      產生分散與集中用的世界（bench-load）
  build-scenario  產生契約情境的世界（bench-scenario）
  load            分散或集中
  scenario        契約情境 S2、S3
  boot            只啟動再停止，用來確認外掛能不能載入
"""
import json, os, pathlib, queue, re, shutil, struct, subprocess, sys, threading, time, zlib

BENCH = re.compile(r"(?:^|\s)BENCH (\{.*\})\s*$")
LEAD_MS = 15000
BUCKET_MS = 5000
TICK = os.sysconf("SC_CLK_TCK") if hasattr(os, "sysconf") else 100


class Abort(Exception):
    """這一場不能繼續，原因會寫進 result.json。"""


def cores():
    """實體核心的清單，每項是同一顆核心的邏輯處理器。讀不到時每個處理器各算一顆。"""
    allowed = os.sched_getaffinity(0)
    found = set()
    for cpu in sorted(allowed):
        try:
            text = pathlib.Path(f"/sys/devices/system/cpu/cpu{cpu}/topology/thread_siblings_list").read_text()
            group = set()
            for part in text.strip().split(","):
                low, _, high = part.partition("-")
                group |= set(range(int(low), int(high or low) + 1))
        except (OSError, ValueError):
            group = {cpu}
        found.add(tuple(sorted(group & allowed)))
    return sorted(found)


def split_cpus(groups, reserve_threads):
    """最後幾顆核心留給假玩家與這支程式，其餘給伺服器。"""
    tail = []
    groups = list(groups)
    while len(groups) > 1 and len(tail) < reserve_threads:
        tail += groups.pop()
    return sorted(c for g in groups for c in g), sorted(tail)


def cpu_seconds(pid):
    text = pathlib.Path(f"/proc/{pid}/stat").read_text()
    fields = text[text.rindex(")") + 2:].split()
    return (int(fields[11]) + int(fields[12])) / TICK


def rss_mb(pid):
    for line in pathlib.Path(f"/proc/{pid}/status").read_text().splitlines():
        if line.startswith("VmRSS:"):
            return int(line.split()[1]) / 1024
    return None


def host_busy_seconds():
    v = [int(x) for x in pathlib.Path("/proc/stat").read_text().splitlines()[0].split()[1:9]]
    return (v[0] + v[1] + v[2] + v[5] + v[6] + v[7]) / TICK, v[7] / TICK


def throttled_ms():
    """這一場與所屬的整組服務被 CPU 配額暫停過多久。讀不到時是 0。"""
    total = 0
    try:
        path = pathlib.Path("/sys/fs/cgroup") / pathlib.Path("/proc/self/cgroup").read_text().strip().split("::")[-1].lstrip("/")
        for folder in (path, path.parent):
            for line in (folder / "cpu.stat").read_text().splitlines():
                if line.startswith("throttled_usec"):
                    total += int(line.split()[1]) / 1000
    except (OSError, ValueError):
        pass
    return round(total)


class Process:
    def __init__(self, args, cwd, cpus, log):
        affinity = (lambda: os.sched_setaffinity(0, cpus)) if cpus else None
        self.p = subprocess.Popen(args, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace",
                                  preexec_fn=affinity)
        self.log = open(log, "w", encoding="utf-8")
        self.lines = queue.Queue()
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for line in self.p.stdout:
            self.log.write(line)
            self.log.flush()
            self.lines.put(line.rstrip("\n"))
        self.lines.put(None)

    def send(self, text):
        self.p.stdin.write(text + "\n")
        self.p.stdin.flush()

    def alive(self):
        return self.p.poll() is None


class Sampler(threading.Thread):
    """每秒記一次伺服器、假玩家與整台主機用掉的 CPU。"""

    def __init__(self, run):
        super().__init__(daemon=True)
        self.run_ = run
        self.rows = []
        self.stop = threading.Event()

    def run(self):
        last = None
        while not self.stop.wait(1):
            now = time.monotonic()
            try:
                server = cpu_seconds(self.run_.server.p.pid)
                load = cpu_seconds(self.run_.load.p.pid) if self.run_.load and self.run_.load.alive() else 0.0
                own = sum(os.times()[:2])
                busy, steal = host_busy_seconds()
                rss = rss_mb(self.run_.server.p.pid)
            except (OSError, ValueError, IndexError):
                last = None
                continue
            row = (now, server, load, own, busy, steal)
            if last and server >= last[1] and load >= last[2]:
                d = now - last[0]
                c = [(b - a) / d for a, b in zip(last[1:], row[1:])]
                self.rows.append({"t": self.run_.now(), "server": round(c[0], 3), "loadgen": round(c[1], 3),
                                  "other": round(max(0.0, c[3] - c[0] - c[1] - c[2]), 3), "steal": round(c[4], 3),
                                  "rssMb": round(rss or 0), "throttledMs": throttled_ms()})
            last = row


class Run:
    def __init__(self, cfg):
        self.cfg = cfg
        self.home = pathlib.Path.cwd()
        self.out = self.home / "out"
        shutil.rmtree(self.out, ignore_errors=True)
        self.out.mkdir()
        self.t0_unix = int(time.time() * 1000)
        self.t0 = time.monotonic()
        self.server = self.load = None
        self.seq = {}
        self.events = []
        self.samples = []
        self.result = {"mode": cfg["mode"], "kind": cfg["kind"], "ok": False, "reasons": [], "steps": []}
        self.control = open(self.out / "control.ndjson", "w", encoding="utf-8")

    def now(self):
        return int((time.monotonic() - self.t0) * 1000)

    def say(self, *words):
        print(f"[{self.now() / 1000:7.1f}]", *words, flush=True)

    # ------------------------------------------------------------ 程序與事件

    def start_server(self):
        java, cfg = self.cfg["java"], self.cfg
        server_cpus, other_cpus = split_cpus(cores(), cfg.get("reserveThreads", 4))
        os.sched_setaffinity(0, other_cpus)
        self.other_cpus = other_cpus
        self.result.update(serverCpus=len(server_cpus), otherCpus=len(other_cpus))
        args = [java, *cfg["jvm"], f"-Xlog:gc:file={self.out / 'gc.log'}:uptimemillis",
                f"-Dbench.runDir={self.out}", f"-Dbench.runId={cfg['runId']}", f"-Dbench.t0UnixMs={self.t0_unix}",
                "-Dterminal.jline=false", "-Dterminal.ansi=false", "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8", "-jar", "server.jar", "--nogui"]
        (self.out / "scenario.json").write_text(json.dumps(cfg["scenario"]) + "\n", encoding="utf-8")
        self.result["jvmStartT"] = self.now()
        self.server = Process(args, self.home, server_cpus, self.out / "console.log")
        self.sampler = Sampler(self)
        self.sampler.start()
        self.wait(lambda: self.done_line, 600, "伺服器啟動")
        self.check_listen()
        need = {"metrics", "load"} if "load" in cfg["mode"] else {"metrics", "scenario"} if "scenario" in cfg["mode"] else set()
        self.wait(lambda: need <= {e["src"] for e in self.events if e["event"] == "ready"}, 60, "測試外掛的 ready")
        self.say("伺服器已啟動")

    done_line = None

    def check_listen(self):
        text = subprocess.run(["ss", "-Htln"], capture_output=True, text=True).stdout
        local = [line.split()[3].replace("[::ffff:127.0.0.1]", "127.0.0.1") for line in text.splitlines() if line.split()]
        if any(not a.startswith("127.0.0.1:") for a in local):
            raise Abort("監聽了非本機位址")

    def pump(self, timeout=0.2):
        """處理兩個程序的輸出。"""
        end = time.monotonic() + timeout
        while True:
            quiet = True
            for source in (self.server, self.load):
                if source is None:
                    continue
                while True:
                    try:
                        line = source.lines.get_nowait()
                    except queue.Empty:
                        break
                    quiet = False
                    if line is None:
                        if source is self.server and not getattr(self, "stopping", False):
                            raise Abort("伺服器提早結束")
                        if source is self.load and not getattr(self, "leaving", False):
                            raise Abort("loadgen 提早結束")
                        break
                    self.line(source, line)
            if not quiet or time.monotonic() >= end:
                return
            time.sleep(0.02)

    def line(self, source, line):
        if source is self.server:
            if "Done (" in line and self.done_line is None:
                self.done_line = line
            found = BENCH.search(line)
            text = found[1] if found else None
        else:
            text = line if line.startswith("{") else None
        if text is None:
            return
        try:
            event = json.loads(text)
        except ValueError:
            return
        self.control.write(json.dumps({"t": self.now(), "ch": event["src"], "dir": "evt", "msg": event}, ensure_ascii=False) + "\n")
        if event["event"] == "sample":
            self.samples.append(event)
        else:
            self.events.append(event)
        if event["event"] in ("fatal", "error"):
            raise Abort(f"{event['src']} 回報 {event['event']}：{json.dumps(event, ensure_ascii=False)[:400]}")
        if event["event"] == "player_left":
            self.result["reasons"].append(f"player_left {event.get('cause')} {event.get('message') or event.get('reason') or ''}"[:300])

    def wait(self, test, seconds, what):
        end = time.monotonic() + seconds
        while True:
            self.pump()
            value = test()
            if value:
                return value
            if time.monotonic() > end:
                raise Abort(f"等待逾時：{what}")

    def send(self, component, cmd, **fields):
        self.seq[component] = seq = self.seq.get(component, 0) + 1
        message = json.dumps({"seq": seq, "cmd": cmd, **fields}, separators=(",", ":"))
        self.control.write(json.dumps({"t": self.now(), "ch": component, "dir": "cmd", "msg": json.loads(message)}) + "\n")
        if component == "loadgen":
            self.load.send(message)
        else:
            self.server.send(f"bench-{component} {message}")
        return seq

    def reply(self, component, seq, event, seconds):
        return self.wait(lambda: next((e for e in self.events if e["src"] == component and e.get("seq") == seq
                                       and e["event"] == event), None), seconds, f"{component} 的 {event}")

    def call(self, component, cmd, event, seconds, **fields):
        return self.reply(component, self.send(component, cmd, **fields), event, seconds)

    # ------------------------------------------------------------ 流程

    def start_bots(self, count):
        cfg = self.cfg
        args = [cfg["java"], "-XX:+UseSerialGC", f"-Xmx{128 + count}m", "-Dstdout.encoding=UTF-8", "-jar", cfg["loadgen"].replace("{HOME}", str(self.home)),
                "--host", "127.0.0.1", "--port", str(cfg["port"]), "--run-dir", str(self.out), "--run-id", cfg["runId"],
                "--t0-unix-ms", str(self.t0_unix)]
        self.load = Process(args, self.out, self.other_cpus, self.out / "loadgen.log")
        self.wait(lambda: any(e["src"] == "loadgen" and e["event"] == "ready" for e in self.events), 30, "loadgen 的 ready")
        interval = cfg.get("joinIntervalMs", 100)
        self.call("loadgen", "join", "bots_ready", 90 + count * interval / 1000 * 3, count=count, intervalMs=interval,
                  viewDistance=cfg["viewDistance"])
        self.say(f"{count} 位假玩家已加入")

    def settle(self, step, window):
        begin = len(self.samples)
        self.call("metrics", "watch", "watching", 30, step=step, windowSeconds=window["windowSeconds"])
        start = time.monotonic()
        while True:
            self.pump(0.5)
            passed = time.monotonic() - start
            recent = self.samples[begin:][-3:]
            settled = passed >= window["minSeconds"] and stable(recent)
            if settled or passed >= window["maxSeconds"]:
                self.say(f"暖機 {passed:.0f} 秒，{'穩定' if settled else '沒有穩定'}", json.dumps(recent[-1:] or None))
                return settled, round(passed, 1)

    def measure(self, step, seconds, extra=()):
        start = self.now() + LEAD_MS
        fields = {"step": step, "measureStartT": start, "buckets": seconds * 1000 // BUCKET_MS, "bucketMs": BUCKET_MS}
        names = ("metrics", "loadgen", *extra)
        seqs = {name: self.send(name, "measure", **fields) for name in names}
        limit = (LEAD_MS + seconds * 1000) / 1000 + 90
        replies = {name: self.reply(name, seq, "measured", limit) for name, seq in seqs.items()}
        self.say("量測完成", json.dumps(replies["loadgen"]))
        return {"startT": start, "endT": start + seconds * 1000, "minMovesPerSec": replies["loadgen"].get("minMovesPerSec"),
                "checks": replies.get("scenario", {}).get("checks"), "pass": replies.get("scenario", {}).get("pass")}

    def load_run(self):
        cfg = self.cfg
        self.server.send(f"bench-load place {cfg['layout']} {cfg['players']} {cfg['spacing']}")
        self.wait(lambda: any(e["event"] == "placing" for e in self.events), 30, "placing")
        self.start_bots(cfg["players"])
        self.wait(lambda: any(e["event"] == "placed" for e in self.events), 180, "玩家就位")
        self.call("loadgen", "path", "path_set", 15, movement=cfg["movement"])
        timing = cfg["scenario"]["timing"]
        settled, took = self.settle(0, timing["warmup"])
        step = self.measure(0, timing["measureSeconds"])
        self.result["steps"].append({"step": 0, "settled": settled, "settleSeconds": took, **step})

    def scenario_run(self):
        cfg, scenario = self.cfg, self.cfg["scenario"]
        self.call("scenario", "prepare", "prepared", 300, structureSha256=cfg["structureSha256"])
        self.start_bots(sum(g["players"] for g in scenario["params"]["groups"]))
        self.call("loadgen", "path", "path_set", 15, movement=scenario["params"]["movement"])
        timing = scenario["timing"]
        for index in range(len(scenario["steps"])):
            self.call("scenario", "step", "step_ready", 300, step=index, scenarioStep=index)
            settled, took = self.settle(index, timing["warmup" if index == 0 else "settle"])
            checked = self.call("scenario", "check", "checked", 60, step=index)
            if not checked["pass"]:
                self.result["reasons"].append("precheck_failed")
            step = self.measure(index, timing["measureSeconds"], ("scenario",))
            self.result["steps"].append({"step": index, "params": scenario["steps"][index], "settled": settled,
                                         "settleSeconds": took, "precheck": checked["checks"], **step})
            if step["pass"] is False:
                self.result["reasons"].append("postcheck_failed")
        self.call("scenario", "finish", "finished", 120)

    def build(self):
        cfg = self.cfg
        if cfg["mode"] == "build-load":
            for command in ("gamerule advance_time false", "gamerule advance_weather false", "time set noon", "weather clear"):
                self.server.send(command)
            self.server.send(f"bench-load build {cfg['plots']} {cfg['spacing']}")
            self.wait(lambda: any(e["event"] == "built" for e in self.events), cfg.get("buildSeconds", 3000), "世界完成")
        else:
            self.result["structureSha256"] = self.call("scenario", "build", "built", 1200)["structureSha256"]
        self.call("metrics", "close", "closed", 30)

    def live_heap(self):
        """玩家還在線上時做一次完整回收，看真正留著的記憶體。在量測時段之後才做，不影響數字。"""
        tool = pathlib.Path(self.cfg["java"]).with_name("jcmd")
        began = self.now()
        done = subprocess.run([str(tool), str(self.server.p.pid), "GC.run"], capture_output=True, text=True, timeout=120)
        self.pump(1.0)
        lines = [x for x in (self.out / "gc.log").read_text(encoding="utf-8").splitlines() if "Pause Full (Diagnostic Command)" in x]
        found = re.search(r"->(\d+)M\(", lines[-1]) if lines else None
        self.result["liveHeapMb"] = int(found[1]) if found else None
        self.say(f"完整回收後 {self.result['liveHeapMb']} MB（{(self.now() - began) / 1000:.1f} 秒，代碼 {done.returncode}）")

    def commands(self, when):
        for command in self.cfg.get(when, []):
            self.server.send(command)
            self.pump(1.0)
            time.sleep(1)

    def go(self):
        mode = self.cfg["mode"]
        self.start_server()
        if mode.startswith("build"):
            self.build()
        elif mode == "boot":
            self.commands("commands")
        else:
            self.load_run() if mode == "load" else self.scenario_run()
            self.commands("commands")
            self.live_heap()
            self.leaving = True
            self.call("loadgen", "leave", "left", 60)
            self.call("loadgen", "quit", "bye", 30)
            self.call("metrics", "close", "closed", 30)
        self.result["ok"] = True

    def stop(self):
        self.stopping = self.leaving = True
        if self.load and self.load.alive():
            self.load.p.kill()
        if self.server and self.server.alive():
            try:
                self.server.send("stop")
            except OSError:
                pass
            began = time.monotonic()
            try:
                self.server.p.wait(600)
                self.result["stopSeconds"] = round(time.monotonic() - began, 1)
            except subprocess.TimeoutExpired:
                self.server.p.kill()
                self.result["reasons"].append("server_hang")
        if self.server:
            self.result["serverExit"] = self.server.p.poll()
            self.sampler.stop.set()
            with open(self.out / "os.ndjson", "w", encoding="utf-8") as f:
                f.writelines(json.dumps(r) + "\n" for r in self.sampler.rows)


def stable(recent):
    """契約 PROTOCOL.md 第 6 節的穩定判定。"""
    if len(recent) < 3:
        return False
    chunks = [s["chunks"] for s in recent]
    mspt = [s["msptMedianMax"] for s in recent]
    return (len({s["regionCount"] for s in recent}) == 1 and max(chunks) - min(chunks) <= max(chunks) * 0.01
            and None not in mspt and max(mspt) - min(mspt) <= max(sorted(mspt)[1] * 0.05, 1.0))


# ---------------------------------------------------------------- 縮小世界檔

def status_of(raw):
    """從區塊 NBT 找出 Status 字串，不完整解析。"""
    i = raw.find(b"\x08\x00\x06Status")
    if i < 0:
        return None
    n = struct.unpack(">H", raw[i + 9:i + 11])[0]
    return raw[i + 11:i + 11 + n].decode()


def strip_region(path):
    """只留下產生完成的區塊，並重新排列。沒有完成的區塊在比較時用不到，留著只會讓檔案變大。"""
    data = path.read_bytes()
    if len(data) < 8192:
        return 0, 0
    kept, total, body, places, stamps = 0, 0, bytearray(), bytearray(4096), bytearray(4096)
    for i in range(1024):
        where = struct.unpack(">I", data[4 * i:4 * i + 4])[0]
        if not where:
            continue
        total += 1
        at = (where >> 8) * 4096
        size, kind = struct.unpack(">IB", data[at:at + 5])
        if kind != 2:
            raise ValueError(f"{path.name} 的壓縮方式是 {kind}")
        if status_of(zlib.decompress(data[at + 5:at + 4 + size])) != "minecraft:full":
            continue
        kept += 1
        blob = data[at:at + 4 + size]
        sectors = -(-len(blob) // 4096)
        struct.pack_into(">I", places, 4 * i, (2 + len(body) // 4096) << 8 | sectors)
        stamps[4 * i:4 * i + 4] = data[4096 + 4 * i:4100 + 4 * i]
        body += blob + bytes(sectors * 4096 - len(blob))
    if kept:
        path.write_bytes(bytes(places) + bytes(stamps) + bytes(body))
    else:
        path.unlink()
    return kept, total


def main():
    cfg = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
    run = Run(cfg)
    try:
        run.go()
    except Abort as e:
        run.result["reasons"].append(str(e))
    except Exception as e:
        run.result["reasons"].append(f"{type(e).__name__}: {e}")
    finally:
        run.stop()
    # 伺服器補完預設值之後的設定，用來列出四種伺服器的差異
    for name in ("server.properties", "bukkit.yml", "spigot.yml"):
        if (run.home / name).is_file():
            (run.out / "config").mkdir(exist_ok=True)
            shutil.copy2(run.home / name, run.out / "config")
    if (run.home / "config").is_dir():
        shutil.copytree(run.home / "config", run.out / "config", dirs_exist_ok=True)
    if cfg["mode"] == "build-load" and run.result["ok"] and cfg.get("strip", True):
        counts = [strip_region(p) for p in sorted(run.home.glob("world/**/region/*.mca"))]
        run.result["chunks"] = {"kept": sum(c[0] for c in counts), "total": sum(c[1] for c in counts)}
    (run.out / "result.json").write_text(json.dumps(run.result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print("結果", json.dumps({k: v for k, v in run.result.items() if k != "steps"}, ensure_ascii=False), flush=True)
    return 0 if run.result["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
