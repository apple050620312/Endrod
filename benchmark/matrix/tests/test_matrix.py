import pathlib, struct, sys, tempfile, unittest, zlib
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import inside, summarize


class Numbers(unittest.TestCase):
    def test_step(self):
        players = [{"step": 0, "bucket": b, "player": p, "ticks": t, "seconds": 5.0}
                   for b, p, t in ((0, "b0000", 110), (0, "b0001", 50), (1, "b0000", 100), (1, "b0001", 75))]
        players.append({"step": 0, "bucket": 1, "player": "b0002", "ticks": 1, "seconds": 1.0})  # 不到半格，不算
        regions = [{"step": 0, "bucket": 0, "players": 2, "seconds": 5.0, "entities": 7, "chunks": 9, "msptSamples": [3, 1, 2, 4]},
                   {"step": 0, "bucket": 0, "players": 0, "seconds": 5.0, "entities": 1, "chunks": 1, "msptSamples": [999]}]
        osrows = [{"t": t, "server": s, "other": 1.0, "steal": 0.0, "rssMb": 5, "loadgen": 0.5} for t, s in ((0, 9.0), (10, 2.0), (20, 4.0), (31, 9.0))]
        n = summarize.step_numbers(players, regions, osrows, 0, 10, 30)
        self.assertAlmostEqual(n["tps"], ((20 + 10) / 2 + (20 + 15) / 2) / 2)
        self.assertEqual((n["tpsLow5"], n["msptP50"], n["msptP95"], n["msptMax"], n["cores"]), (10.0, 2, 4, 4, 3.0))
        self.assertEqual((n["entities"], n["chunks"], n["regions"], n["players"]), (8, 10, 1, 2))

    def test_group_ignores_the_idle_region(self):
        players = [{"step": 0, "bucket": 0, "player": p, "regionId": r, "ticks": 100, "seconds": 5.0}
                   for p, r in (("b0000", "hot"), ("b0001", "hot"), ("b0002", "idle"))]
        regions = [{"step": 0, "bucket": 0, "regionId": r, "seconds": 5.0, "msptSamples": m} for r, m in (("hot", [40, 50]), ("idle", [1, 1]))]
        got = summarize.group_mspt(players, regions, {"b0000", "b0001"}, 0)
        self.assertEqual(got, {"msptP50": 40, "msptP95": 50, "msptMax": 50})

    def test_run_that_never_started(self):
        with tempfile.TemporaryDirectory() as d:
            (pathlib.Path(d) / "result.json").write_text('{"ok": false, "reasons": ["no result"]}', encoding="utf-8")
            result, steps = summarize.summarize(d)
        self.assertEqual((result["ok"], result["rigs"], steps), (False, None, []))

    def test_one_round_cannot_be_judged(self):
        self.assertEqual(summarize.judge(None, None, 0, True), "只有一輪，不能判斷")

    def test_interval(self):
        mean, half = summarize.interval([1, 2, 3, None])
        self.assertAlmostEqual(mean, 2)
        self.assertAlmostEqual(half, 4.303 / 3 ** 0.5)
        self.assertEqual(summarize.interval([None]), (None, None))


    def test_paired_ratio_uses_only_complete_rounds(self):
        mean, low, high = summarize.paired_ratio([10, 20, None, 40], [5, 10, 7, 20])
        self.assertAlmostEqual(mean, 0.5)
        self.assertAlmostEqual(low, 0.5)
        self.assertAlmostEqual(high, 0.5)

    def test_judge(self):
        self.assertEqual(summarize.judge(0.8, 0.9, 1, False), "較好")
        self.assertEqual(summarize.judge(0.8, 0.9, 1, True), "較差")
        self.assertEqual(summarize.judge(0.8, 1.1, 1, False), "看不出差別")
        self.assertEqual(summarize.judge(None, None, 0, True), "只有一輪，不能判斷")


class World(unittest.TestCase):
    def test_strip_keeps_only_finished_chunks(self):
        def chunk(status):
            body = zlib.compress(b"\x08\x00\x06Status" + struct.pack(">H", len(status)) + status.encode() + b"x" * 9000)
            blob = struct.pack(">IB", len(body) + 1, 2) + body
            return blob + bytes(-len(blob) % 4096)
        full, half = chunk("minecraft:full"), chunk("minecraft:noise")
        table = bytearray(8192)
        struct.pack_into(">I", table, 0, 2 << 8 | len(half) // 4096)
        struct.pack_into(">I", table, 4 * 5, 2 + len(half) // 4096 << 8 | len(full) // 4096)
        with tempfile.TemporaryDirectory() as d:
            p = pathlib.Path(d) / "r.0.0.mca"
            p.write_bytes(bytes(table) + half + full)
            self.assertEqual(inside.strip_region(p), (1, 2))
            data = p.read_bytes()
            self.assertEqual(struct.unpack_from(">I", data, 0)[0], 0)
            self.assertEqual(struct.unpack_from(">I", data, 20)[0], 2 << 8 | len(full) // 4096)
            self.assertEqual(data[8192:], full)


class Rules(unittest.TestCase):
    def test_stable(self):
        s = lambda m, c=100, r=1: {"regionCount": r, "chunks": c, "msptMedianMax": m}
        self.assertTrue(inside.stable([s(10), s(10.9), s(10.5)]))
        self.assertFalse(inside.stable([s(10), s(11.1), s(10.5)]))
        self.assertFalse(inside.stable([s(10), s(10), s(10, c=102)]))
        self.assertFalse(inside.stable([s(10), s(10, r=2), s(10)]))
        self.assertFalse(inside.stable([s(10), s(None), s(10)]))
        self.assertFalse(inside.stable([s(10), s(10)]))

    def test_cpus(self):
        server, other = inside.split_cpus([(i, i + 16) for i in range(16)], 4)
        self.assertEqual(other, [14, 15, 30, 31])
        self.assertEqual(len(server), 28)


if __name__ == "__main__":
    unittest.main()
