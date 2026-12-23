"""每一種存檔問題都要抓得到，而且訊息要指向正確的位置；正確的存檔不可以誤報。"""

from __future__ import annotations

import contextlib
import copy
import gzip
import hashlib
import io
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CONTRACT = ROOT.parent / "contract"
FIXTURES = Path(__file__).parent / "fixtures"
sys.path[:0] = [str(ROOT), str(Path(__file__).parent)]

import savegen as gen  # noqa: E402
from lightcone_verifier import lz4block  # noqa: E402
from lightcone_verifier import nbt as reader  # noqa: E402
from lightcone_verifier.__main__ import main  # noqa: E402
from savegen import COW, GOLD, IRON, OVERWORLD, Save, block, entity, shulker, slot, stack, uuid_text  # noqa: E402

PARAMS = json.loads((CONTRACT / "scenarios/S8.default.json").read_text(encoding="utf-8"))["params"]


class Case(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.tmp = Path(folder.name)
        self.world, self.run_dir = self.tmp / "world", self.tmp / "run"
        self.save = Save(copy.deepcopy(PARAMS))
        self.run_json = gen.write_run(self.run_dir, self.save, CONTRACT)

    def edit(self, name: str, change) -> None:
        path = self.run_dir / name
        document = json.loads(path.read_text(encoding="utf-8"))
        change(document)
        gen.write_json(path, document)

    def edit_lines(self, name: str, change) -> None:
        path = self.run_dir / name
        rows = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
        gen.write_lines(path, change(rows))

    def verify(self, write: bool = True) -> dict:
        """執行整個工具，回傳 correctness.json；問題清單放在 self.findings。"""
        if write:
            self.save.write(self.world)
        details = self.run_dir / "details.json"
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = main(["--run-dir", str(self.run_dir), "--world", str(self.world), "--details", str(details)])
        self.stderr = err.getvalue()
        self.assertNotEqual(code, 2, self.stderr)
        result = json.loads((self.run_dir / "correctness.json").read_text(encoding="utf-8"))
        self.details = json.loads(details.read_text(encoding="utf-8"))
        self.findings = self.details["findings"]
        self.assertEqual(code, {"pass": 0, "fail": 1, "inconclusive": 3}[result["status"]])
        return result

    def finding(self, code: str, **expected) -> dict:
        rows = [f for f in self.findings if f["code"] == code and all(f.get(k) == v for k, v in expected.items())]
        self.assertTrue(rows, f"沒有 {code} {expected}，只有：\n{self.stderr}")
        return rows[0]

    def assert_items(self, result: dict, status: str, **actual) -> None:
        self.assertEqual(result["checks"]["items"]["status"], status, self.stderr)
        got = {r["item"].removeprefix("minecraft:"): r["actual"] for r in result["checks"]["items"]["byItem"]}
        for item, count in actual.items():
            self.assertEqual(got[item], count, self.stderr)

    def rig_blocks(self, site: str = "siteA") -> list[dict]:
        return self.save.region[self.save.rig_chunks[site]]["block_entities"]

    def mca(self, storage: str = "region", x: int = 0, z: int = 0) -> Path:
        return self.world / OVERWORLD / storage / f"r.{x}.{z}.mca"


class CorrectSave(Case):
    def test_passes_without_findings(self):
        result = self.verify()
        self.assertEqual(result["status"], "pass", self.stderr)
        self.assertEqual(self.findings, [])
        self.assert_items(result, "pass", iron_ingot=2048, gold_ingot=1536)
        self.assertEqual(result["checks"]["entities"]["found"], 200)
        self.assertEqual(result["checks"]["churn"], {"status": "pass", "merges": 12, "splits": 11, "minMerges": 10, "minSplits": 10})

    def test_every_compression(self):
        for kind in (1, 2, 3, 4):
            with self.subTest(kind=kind):
                self.save.kind = kind
                self.assertEqual(self.verify()["status"], "pass", self.stderr)
                shutil.rmtree(self.world)

    def test_external_chunks(self):
        self.save.external = {("region", self.save.rig_chunks["siteA"]), ("entities", (0, 0))}
        self.assertEqual(self.verify()["status"], "pass", self.stderr)

    def test_items_in_every_known_place(self):
        """把一名玩家的 512 個金錠改放在各種位置，總數不變。"""
        player = next(iter(self.save.players.values()))
        player["Inventory"] = [slot(0, shulker(stack(GOLD, 64), stack("minecraft:bundle", 1, bundle_contents=[stack(GOLD, 30), stack(GOLD, 2)]))),
                               slot(1, stack("minecraft:crossbow", 1, charged_projectiles=[GOLD]))]
        player["EnderItems"] = [slot(26, stack(GOLD, 64))]
        player["equipment"] = {"offhand": stack(GOLD, 31)}
        player["RootVehicle"] = {"Attach": gen.uuid_ints(uuid_text(9001)),
                                 "Entity": entity("chest_minecart", uuid_text(9001), 8, 64, 8, Items=[slot(26, stack(GOLD, 32))])}
        add = self.save.add_entity
        add(entity("item_frame", uuid_text(9002), 1, 64, 1, Item=stack(GOLD, 1)))
        add(entity("hopper_minecart", uuid_text(9003), 1, 64, 1, Items=[slot(4, stack(GOLD, 31))]))
        add(entity("oak_chest_boat", uuid_text(9004), 1, 64, 1, Items=[slot(20, stack(GOLD, 32))],
                   Passengers=[entity("allay", uuid_text(9005), 1, 64, 1, Inventory=[stack(GOLD, 32)], equipment={"mainhand": stack(GOLD, 32)})]))
        self.save.add_block(block("crafter", 1, 70, 1, Items=[slot(8, stack(GOLD, 32))]))
        self.save.add_block(block("decorated_pot", 2, 70, 1, item=stack(GOLD, 32), sherds={}))
        self.save.add_block(block("jukebox", 3, 70, 1, RecordItem=stack(GOLD, 1)))
        self.save.add_block(block("shulker_box", 4, 70, 1, Items=[slot(0, stack(GOLD, 31))]))
        # 上面共 448 個，地上本來就有這名玩家的 64 個。
        result = self.verify()
        self.assert_items(result, "inconclusive", gold_ingot=1536)
        self.assertEqual({f["code"] for f in self.findings}, {"wrong_place"}, self.stderr)

    def test_villager_offers_are_not_items(self):
        self.save.add_entity(entity("villager", uuid_text(9001), 1, 64, 1, Offers={"Recipes": [{"buy": stack(GOLD, 8), "sell": stack(IRON, 1)}]}))
        self.assertEqual(self.verify()["status"], "pass", self.stderr)

    def test_paper_server_has_no_churn(self):
        self.edit("run.json", lambda run: run["server"].update(kind="paper", tickThreads=None, scheduler=None, gridExponent=None))
        self.assertIsNone(self.verify()["checks"]["churn"])


class ItemErrors(Case):
    def test_one_missing_from_a_container(self):
        hopper = self.rig_blocks()[1]
        hopper["Items"] = []
        result = self.verify()
        self.assert_items(result, "fail", iron_ingot=2047, gold_ingot=1536)
        found = self.finding("rig_total", actual=127)
        self.assertEqual((found["world"], found["chunk"], found["pos"]), ("minecraft:overworld", [3, 0], [48, 80, 0]))
        self.finding("site_total", expected=1024, actual=1023, chunk=[3, 0])
        self.finding("total_mismatch", item=IRON, expected=2048, actual=2047)

    def test_one_extra_in_a_container(self):
        self.rig_blocks("siteB")[2]["Items"][0]["count"] += 1
        self.assert_items(self.verify(), "fail", iron_ingot=2049)
        self.assertEqual(self.finding("rig_total", actual=129)["chunk"], [125, 0])

    def test_duplicated_stack_on_the_ground(self):
        self.save.add_entity(entity("item", uuid_text(0xE100), 20, 64, 8, Item=stack(GOLD, 64)))
        self.assert_items(self.verify(), "fail", gold_ingot=1600)
        self.assertIn({"count": 64, "holder": "item", "path": "Entities[4].Item", "world": "minecraft:overworld",
                       "file": f"{OVERWORLD}/entities/r.0.0.mca", "chunk": [1, 0], "pos": [20.0, 64.0, 8.0]}, self.details["itemPlaces"][GOLD])

    def test_one_missing_from_nested_container(self):
        player = next(iter(self.save.players.values()))
        bundle = stack("minecraft:bundle", 1, bundle_contents=[stack(GOLD, 63)])
        player["Inventory"][0] = slot(0, shulker(stack("minecraft:stone", 1), bundle))
        self.assert_items(self.verify(), "fail", gold_ingot=1535)
        nested = [p for p in self.details["itemPlaces"][GOLD] if p["count"] == 63]
        self.assertEqual([p["path"] for p in nested],
                         ["Inventory[0].components.minecraft:container[1].item.components.minecraft:bundle_contents[0]"])
        self.assertEqual(nested[0]["player"], next(iter(self.save.players)))

    def test_unknown_container(self):
        self.rig_blocks()[0]["id"] = "minecraft:brand_new_box"
        self.assert_items(self.verify(), "inconclusive", iron_ingot=None, gold_ingot=1536)
        found = self.finding("unknown_structure", item=IRON)
        self.assertEqual((found["pos"], found["path"]), ([48, 80, 0], "block_entities[0].Items[0].id"))
        self.assertIn("brand_new_box", found["message"])

    def test_unknown_component_even_when_total_matches(self):
        next(iter(self.save.players.values()))["Inventory"].append(slot(20, stack("minecraft:stone", 1, future_storage=[stack(GOLD, 1)])))
        self.assert_items(self.verify(), "inconclusive", iron_ingot=2048, gold_ingot=None)
        self.assertIn("future_storage", self.finding("unknown_structure")["path"])

    def test_unknown_structure_does_not_hide_an_excess(self):
        self.rig_blocks()[0]["mystery"] = IRON
        self.rig_blocks()[0]["Items"].append(slot(5, stack(IRON, 1)))
        self.assert_items(self.verify(), "fail", iron_ingot=2049)

    def test_item_name_in_skipped_section(self):
        self.save.region[0, 0]["sections"][0]["weird"] = IRON
        self.assert_items(self.verify(), "inconclusive", iron_ingot=None)
        self.assertEqual(self.finding("unknown_structure")["chunk"], [0, 0])

    def test_item_name_in_saved_data(self):
        self.save.write(self.world)
        (self.world / "data/minecraft/storage.dat").write_bytes(gzip.compress(gen.nbt({"data": {"kept": stack(GOLD, 3)}})))
        self.assert_items(self.verify(write=False), "inconclusive", gold_ingot=None)
        self.finding("unknown_structure", file="data/minecraft/storage.dat")

    def test_stack_that_cannot_be_loaded(self):
        for change, text in (({"count": 128}, "128"), ({"Slot": gen.Byte(30)}, "30")):
            with self.subTest(change):
                self.save = Save(copy.deepcopy(PARAMS))
                barrel = self.rig_blocks()[0]
                barrel["Items"] = [slot(0, stack(IRON, 64)), slot(1, stack(IRON, 43))]
                if "count" in change:
                    barrel["Items"] = [slot(0, stack(IRON, 107))]
                    change = {"count": 107}
                    text = "107"
                barrel["Items"][0].update(change)
                self.assert_items(self.verify(), "fail", iron_ingot=2048)
                self.assertIn(text, self.finding("unloadable_item", pos=[48, 80, 0])["message"])
                shutil.rmtree(self.world)

    def test_items_moved_between_sites(self):
        a, b = self.rig_blocks("siteA")[0], self.rig_blocks("siteB")[0]
        a["Items"][0]["count"] -= 1
        b["Items"][1]["count"] += 1
        self.assert_items(self.verify(), "inconclusive", iron_ingot=2048)
        self.finding("site_total", actual=1023)
        self.finding("site_total", actual=1025)

    def test_items_moved_between_loops(self):
        self.rig_blocks()[0]["Items"][0]["count"] -= 1
        self.rig_blocks()[4]["Items"][1]["count"] += 1
        self.assert_items(self.verify(), "inconclusive", iron_ingot=2048)
        self.assertEqual([f["actual"] for f in self.findings if f["code"] == "rig_total"], [127, 129])

    def test_duplicate_block_entity(self):
        self.rig_blocks().append(copy.deepcopy(self.rig_blocks()[2]))
        self.assert_items(self.verify(), "fail", iron_ingot=2068)
        self.finding("duplicate_block_entity", pos=[49, 80, 1])


class EntityErrors(Case):
    def entities(self, result: dict) -> dict:
        return result["checks"]["entities"]

    def test_missing(self):
        lost = self.save.entities[0, 0]["Entities"].pop(0)
        uuid = next(m["uuid"] for m in self.save.mobs if gen.uuid_ints(m["uuid"]) == lost["UUID"])
        check = self.entities(self.verify())
        self.assertEqual((check["status"], check["found"], check["missing"]), ("fail", 199, [uuid]))
        self.assertIn("siteA", self.finding("missing_entity", entity=uuid)["message"])

    def test_same_uuid_in_two_chunks(self):
        self.save.add_entity(entity("cow", uuid_text(1), 20, 64, 20))
        check = self.entities(self.verify())
        self.assertEqual((check["status"], check["found"], check["duplicated"], check["unexpected"]), ("fail", 200, [uuid_text(1)], []))
        message = self.finding("duplicated_entity", entity=uuid_text(1))["message"]
        self.assertIn("(-2, -2)", message)
        self.assertIn("(1, 1)", message)

    def test_duplicate_between_player_vehicle_and_world(self):
        uuid, root = next(iter(self.save.players.items()))
        root["RootVehicle"] = {"Entity": entity("horse", uuid_text(9001), 8, 64, 8)}
        self.save.add_entity(entity("horse", uuid_text(9001), 8, 64, 8))
        self.assertEqual(self.entities(self.verify())["duplicated"], [uuid_text(9001)])
        self.assertIn(uuid, self.finding("duplicated_entity")["message"])

    def test_dropped_item_with_duplicate_uuid(self):
        self.save.add_entity(entity("item", uuid_text(0xE000), 40, 64, 8, Item=stack("minecraft:stone", 1)))
        self.assertEqual(self.entities(self.verify())["duplicated"], [uuid_text(0xE000)])

    def test_unlisted_cow(self):
        self.save.add_entity(entity("cow", uuid_text(5000), 20, 64, 20))
        check = self.entities(self.verify())
        self.assertEqual((check["status"], check["found"], check["unexpected"]), ("fail", 200, [uuid_text(5000)]))
        self.finding("unexpected_entity", chunk=[1, 1], pos=[20.0, 64.0, 20.0])

    def test_unlisted_passenger(self):
        self.save.add_entity(entity("boat", uuid_text(5000), 20, 64, 20, Passengers=[entity("cow", uuid_text(5001), 20, 64, 20)]))
        self.assertEqual(self.entities(self.verify())["unexpected"], [uuid_text(5001)])

    def test_entity_in_wrong_chunk(self):
        cow = self.save.entities[0, 0]["Entities"].pop(0)
        self.save.add_entity(cow, chunk=(1, 0))
        check = self.entities(self.verify())
        self.assertEqual((check["status"], check["found"], check["missing"], check["duplicated"]), ("fail", 200, [], []))
        found = self.finding("misplaced_entity")
        self.assertEqual((found["chunk"], found["pos"][0]), ([1, 0], 3.5))
        self.assertIn("(0, 0)", found["message"])

    def test_negative_coordinates_belong_to_the_floored_chunk(self):
        self.save.add_entity(entity("armor_stand", uuid_text(9001), -0.01, 64, -16.0), chunk=(-1, -1))
        self.assertEqual(self.verify()["status"], "pass", self.stderr)

    def test_mob_moved_to_the_other_site(self):
        cow = self.save.entities[0, 0]["Entities"].pop(0)
        cow["Pos"][0] += 128 * 16
        self.save.add_entity(cow)
        self.assertEqual(self.entities(self.verify())["status"], "inconclusive")
        self.finding("wrong_site", chunk=[128, 0])

    def test_entity_without_uuid(self):
        del self.save.add_entity(entity("pig", uuid_text(9001), 1, 64, 1))["UUID"]
        self.assertEqual(self.entities(self.verify())["status"], "inconclusive")
        self.finding("bad_entity", chunk=[0, 0])


class DamagedSave(Case):
    def assert_unreadable(self, result: dict, **place) -> dict:
        """讀不出來時兩項都是 inconclusive，數量是 null。"""
        self.assert_items(result, "inconclusive", iron_ingot=None, gold_ingot=None)
        check = result["checks"]["entities"]
        self.assertEqual((check["status"], check["found"], check["missing"]), ("inconclusive", None, []))
        self.assertEqual(result["status"], "inconclusive")
        return self.finding("unreadable", **place)

    def patch(self, path: Path, change) -> None:
        blob = bytearray(path.read_bytes())
        path.write_bytes(change(blob) or blob)

    @staticmethod
    def entry(x: int, z: int) -> int:
        return 4 * ((x & 31) + (z & 31) * 32)

    def test_flipped_bytes_in_a_chunk(self):
        self.save.write(self.world)

        def change(blob):
            start = (struct.unpack_from(">I", blob, self.entry(3, 0))[0] >> 8) * 4096
            blob[start + 60] ^= 0xFF

        self.patch(self.mca(), change)
        self.assert_unreadable(self.verify(write=False), chunk=[3, 0], file=f"{OVERWORLD}/region/r.0.0.mca")

    def test_header_problems(self):
        """（說明, 檔頭的值, 訊息）"""
        for name, value, text in (("和檔頭重疊", 1 << 8 | 1, "檔頭重疊"), ("扇區數 0", 5 << 8, "扇區數是 0"),
                                  ("超出檔案", 60000 << 8 | 1, "超出檔案結尾")):
            with self.subTest(name):
                self.save.write(self.world)
                self.patch(self.mca(), lambda blob: struct.pack_into(">I", blob, self.entry(0, 0), value))
                self.assertIn(text, self.assert_unreadable(self.verify(write=False), chunk=[0, 0])["message"])
                shutil.rmtree(self.world)

    def test_overlapping_sectors(self):
        self.save.write(self.world)

        def change(blob):
            entry = struct.unpack_from(">I", blob, self.entry(0, 0))[0]
            struct.pack_into(">I", blob, self.entry(20, 20), entry)

        self.patch(self.mca(), change)
        result = self.verify(write=False)
        self.assertIn("都使用扇區", self.assert_unreadable(result)["message"])
        self.assertIn("(0, 0)", self.finding("unreadable", chunk=[20, 20])["message"])

    def test_file_cut_while_writing(self):
        self.save.write(self.world)
        self.patch(self.mca("entities"), lambda blob: blob[:-3000])
        self.assertIn("倍數", self.assert_unreadable(self.verify(write=False), file=f"{OVERWORLD}/entities/r.0.0.mca")["message"])

    def test_header_only_partly_written(self):
        self.save.write(self.world)
        self.patch(self.mca("poi") if self.mca("poi").exists() else self.mca(), lambda blob: blob[:5000])
        self.assertIn("檔頭只有 5000", self.assert_unreadable(self.verify(write=False))["message"])

    def test_empty_region_file_is_normal(self):
        self.save.write(self.world)
        self.mca("entities", 9, 9).write_bytes(b"")
        self.assertEqual(self.verify(write=False)["status"], "pass", self.stderr)

    def test_missing_external_file(self):
        self.save.external = {("region", (3, 0))}
        self.save.write(self.world)
        (self.world / OVERWORLD / "region/c.3.0.mcc").unlink()
        self.assertIn("c.3.0.mcc", self.assert_unreadable(self.verify(write=False), chunk=[3, 0])["message"])

    def test_unused_external_file(self):
        self.save.write(self.world)
        (self.world / OVERWORLD / "region/c.3.0.mcc").write_bytes(b"old")
        self.assertEqual(self.verify(write=False)["status"], "inconclusive")
        self.finding("orphan_external", file=f"{OVERWORLD}/region/c.3.0.mcc")

    def test_chunk_stored_under_another_position(self):
        self.save.region[0, 0]["xPos"] = 7
        self.assertIn("(7, 0)", self.assert_unreadable(self.verify(), chunk=[0, 0])["message"])

    def test_truncated_nbt(self):
        """未壓縮的區塊沒有檢查碼，只能靠 NBT 結構發現。"""
        self.save.kind = 3
        self.save.region[0, 0] = gen.nbt(self.save.region[0, 0])[:-40]
        self.assert_unreadable(self.verify(), chunk=[0, 0])

    def test_unknown_compression(self):
        self.save.write(self.world)

        def change(blob):
            blob[(struct.unpack_from(">I", blob, self.entry(0, 0))[0] >> 8) * 4096 + 4] = 9

        self.patch(self.mca(), change)
        self.assertIn("不認得的壓縮方式 9", self.assert_unreadable(self.verify(write=False), chunk=[0, 0])["message"])

    def test_other_data_version(self):
        self.save.entities[0, 0]["DataVersion"] = 5100
        self.assertIn("5100", self.assert_unreadable(self.verify(), chunk=[0, 0])["message"])

    def test_missing_entity_list(self):
        del self.save.entities[0, 0]["Entities"]
        self.assert_unreadable(self.verify(), chunk=[0, 0])

    def test_damaged_player(self):
        self.save.write(self.world)
        path = next((self.world / "players/data").glob("*.dat"))
        self.patch(path, lambda blob: blob[:-20])
        self.assert_unreadable(self.verify(write=False), file=f"players/data/{path.name}")

    def test_damaged_poi(self):
        self.save.poi[0, 0] = b"\x0a\0\0\x63"
        self.assert_unreadable(self.verify(), file=f"{OVERWORLD}/poi/r.0.0.mca")

    def test_misplaced_poi_record(self):
        record = {"pos": gen.Ints((100, 64, 3)), "type": "minecraft:home", "free_tickets": 1}
        self.save.poi[0, 0] = {"DataVersion": gen.DATA_VERSION, "Sections": {"4": {"Valid": gen.Byte(1), "Records": [record]}}}
        self.assertEqual(self.verify()["status"], "inconclusive")
        self.finding("bad_poi", pos=[100, 64, 3])

    def test_leftover_files(self):
        uuid = uuid_text(0xF000)
        for name in (f"{OVERWORLD}/region/tmp123.tmp", f"players/data/{uuid}-99.dat", "level77.dat",
                     f"{OVERWORLD}/region/r.0.0.mca.123.backup", f"players/data/{uuid}_corrupted_2026.dat", "region/r.0.0.mca"):
            with self.subTest(name):
                self.save.write(self.world)
                (self.world / name).parent.mkdir(parents=True, exist_ok=True)
                (self.world / name).write_bytes(b"x")
                self.assert_unreadable(self.verify(write=False), file=name)
                shutil.rmtree(self.world)

    def test_not_a_world(self):
        self.world.mkdir()
        self.assert_unreadable(self.verify(write=False), file="level.dat")

    def test_excess_in_a_damaged_save_is_mentioned(self):
        self.rig_blocks()[0]["Items"].append(slot(9, stack(IRON, 5)))
        self.save.poi[0, 0] = b"\x0a\0\0\x63"
        self.assert_unreadable(self.verify())
        self.assertIn("很可能是複製", self.finding("total_unknown", item=IRON, actual=2053)["message"])

    def test_server_crash(self):
        self.edit("run.json", lambda run: run["validity"].update(status="failed", reasons=["server_crash"]))
        self.rig_blocks()[1]["Items"] = []
        result = self.verify()
        self.assert_items(result, "inconclusive", iron_ingot=None)
        self.finding("unclean_stop")

    @unittest.skipUnless(os.name == "nt", "POSIX 的檔案鎖在同一個程序內不會互相衝突")
    def test_running_server(self):
        import msvcrt

        self.save.write(self.world)
        with open(self.world / "session.lock", "r+b") as handle:
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 3)
            result = self.verify(write=False)
            handle.seek(0)
            msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 3)
        self.assert_unreadable(result, file="session.lock")


class Rigs(Case):
    def failed(self, kind: str = "clocks") -> list[dict]:
        check = self.verify()["checks"][kind]
        self.assertEqual(check["status"] == "fail", bool(check["failedRigs"]))
        return check["failedRigs"]

    def change(self, rig: str, **values) -> None:
        self.edit_lines("rigs.ndjson", lambda rows: [{**r, **values} if r["rigId"] == rig else r for r in rows])

    def test_count_mismatch(self):
        self.change("clock-siteA-03", count=238)
        self.assertEqual(self.failed(), [{"step": 0, "rigId": "clock-siteA-03", "cause": "count_mismatch"}])

    def test_off_by_one_is_allowed(self):
        self.change("clock-siteA-03", count=239)
        self.assertEqual(self.failed(), [])

    def test_frozen_comes_before_mismatch(self):
        self.change("hopper-siteB-00", ticks=0, count=5)
        self.assertEqual(self.failed("hoppers"), [{"step": 0, "rigId": "hopper-siteB-00", "cause": "frozen"}])

    def test_missing(self):
        self.edit_lines("rigs.ndjson", lambda rows: [r for r in rows if r["rigId"] != "clock-siteB-07"])
        self.assertEqual(self.failed(), [{"step": 0, "rigId": "clock-siteB-07", "cause": "missing"}])

    def test_bad_metadata_is_not_a_pass(self):
        self.change("clock-siteA-03", periodTicks=40, count=120)
        self.assertEqual(self.verify()["checks"]["clocks"]["status"], "inconclusive")

    def test_everything_stopped_is_not_a_pass(self):
        self.edit_lines("players.ndjson", lambda rows: [{**r, "ticks": 0} for r in rows])
        self.edit_lines("rigs.ndjson", lambda rows: [{**r, "ticks": 0, "count": 0} for r in rows])
        self.assertEqual(self.verify()["checks"]["clocks"]["status"], "inconclusive")

    def test_truncated_line(self):
        path = self.run_dir / "rigs.ndjson"
        path.write_text(path.read_text(encoding="utf-8") + '{"t":1', encoding="utf-8")
        self.assertEqual(self.verify()["checks"]["clocks"]["status"], "inconclusive")
        self.edit("run.json", lambda run: run["validity"].update(status="failed", reasons=["bot_kicked"]))
        self.assertEqual(self.verify(write=False)["checks"]["clocks"]["status"], "pass")

    def test_not_enough_churn(self):
        self.edit_lines("players.ndjson", lambda rows: [{**r, "regionId": "w0:1"} for r in rows])
        result = self.verify()
        self.assertEqual(result["checks"]["churn"]["status"], "inconclusive")
        self.assertEqual(result["status"], "inconclusive")


class Inputs(Case):
    def test_no_manifest(self):
        (self.run_dir / "manifest.json").unlink()
        result = self.verify()
        self.assert_items(result, "inconclusive", iron_ingot=2048)
        self.assertEqual(result["checks"]["entities"]["expected"], 200)

    def test_manifest_of_another_run(self):
        self.edit("manifest.json", lambda m: m.update(runId="002_B_S8-test"))
        self.assertEqual(self.verify()["checks"]["entities"]["status"], "inconclusive")

    def test_manifest_disagrees_with_scenario(self):
        self.edit("manifest.json", lambda m: m["trackedItems"][0].update(count=2047))
        self.rig_blocks()[1]["Items"] = []
        self.assert_items(self.verify(), "inconclusive", iron_ingot=2047)
        self.finding("manifest_mismatch")

    def test_output_inside_world_is_refused(self):
        self.save.write(self.world)
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(main(["--run-dir", str(self.run_dir), "--world", str(self.tmp)]), 2)


class Contract(Case):
    def validate(self, run_dir: Path) -> None:
        done = subprocess.run([sys.executable, str(CONTRACT / "validate.py"), "--run-dir", str(run_dir)], capture_output=True, encoding="utf-8")
        self.assertEqual(done.returncode, 0, done.stdout + done.stderr)

    def test_output_passes_contract(self):
        self.verify()
        self.validate(self.run_dir)
        self.rig_blocks()[1]["Items"] = []
        self.save.entities[0, 0]["Entities"].pop(0)
        self.save.add_entity(entity("cow", uuid_text(1), 20, 64, 20))
        self.edit_lines("rigs.ndjson", lambda rows: rows[1:])
        shutil.rmtree(self.world)
        self.assertEqual(self.verify()["status"], "fail")
        self.validate(self.run_dir)
        (self.world / "level.dat").unlink()
        self.assertEqual(self.verify(write=False)["checks"]["items"]["status"], "inconclusive")
        self.validate(self.run_dir)

    def test_contract_example_s3(self):
        run_dir = self.tmp / "example"
        shutil.copytree(CONTRACT / "examples/run-dir", run_dir)
        expected = json.loads((run_dir / "correctness.json").read_text(encoding="utf-8"))
        (run_dir / "correctness.json").unlink()
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(main(["--run-dir", str(run_dir)]), 0)
        self.assertEqual(json.loads((run_dir / "correctness.json").read_text(encoding="utf-8")), expected)
        self.validate(run_dir)

    def test_contract_rig_cases(self):
        """和契約的手算案例比對每個 step 的 rigsPass。"""
        from lightcone_verifier.findings import Findings
        from lightcone_verifier.rigs import check_rigs

        folder = CONTRACT / "metrics-cases/05-neighbor-and-rigs"
        case = json.loads((folder / "case.json").read_text(encoding="utf-8"))
        rows, players = ([json.loads(line) for line in (folder / f"{n}.ndjson").read_text(encoding="utf-8").splitlines()] for n in ("rigs", "players"))
        self.assertTrue(rows)
        for step in case["steps"]:
            failed = set()
            for kind in ("clock", "hopper"):
                # 這個案例只列出部分裝置，所以裝置數設為 0，只看既有的行。
                rigs = {"clocksPerSite": 0, "hoppersPerSite": 0, "clockPeriodTicks": 20, "hopperPeriodTicks": 8}
                run = {"steps": [{"step": step["step"], "status": "measured"}], "load": {"groups": case["groups"]},
                       "scenario": {"id": "S3", "params": {"rigs": rigs}}}
                failed |= {f["cause"] for f in check_rigs(kind, run, rows, players, Findings())["failedRigs"]}
            distance = step["params"]["separationChunks"]
            self.assertEqual(failed, {80: {"count_mismatch"}, 48: {"frozen"}}.get(distance, set()), distance)


class ReadOnly(Case):
    def test_nothing_in_the_world_changes(self):
        self.save.external = {("region", (3, 0))}
        self.save.write(self.world)

        def state():
            return {p.relative_to(self.world): (p.stat().st_mtime_ns, p.is_dir() or hashlib.sha256(p.read_bytes()).hexdigest())
                    for p in self.world.rglob("*")}

        before = state()
        for path in self.world.rglob("*"):
            if path.is_file():
                path.chmod(0o444)
        self.addCleanup(lambda: [p.chmod(0o666) for p in self.world.rglob("*") if p.is_file()])
        self.assertEqual(self.verify(write=False)["status"], "pass", self.stderr)
        self.assertEqual(state(), before)

    def test_change_during_scan_is_noticed(self):
        from lightcone_verifier.world import Scanner

        original = Scanner.level

        def touching(scanner):
            original(scanner)
            (self.world / "late.txt").write_bytes(b"x")

        Scanner.level = touching
        self.addCleanup(setattr, Scanner, "level", original)
        self.assertEqual(self.verify()["status"], "inconclusive")
        self.finding("unreadable", file="late.txt")


class Formats(unittest.TestCase):
    def test_lz4_from_lz4_java(self):
        """fixtures 是 lz4-java 1.10.1 的 LZ4BlockOutputStream 實際輸出。"""
        expected = {"empty": (0, hashlib.sha256(b"").hexdigest()), "small": (3, hashlib.sha256(b"abc").hexdigest()),
                    "mixed": (144375, "954d866c2cc76a8f745cf09375ab6ff8b3eaef18357e9cdd543e28ccdeb70627")}
        for name, (size, digest) in expected.items():
            packed = (FIXTURES / f"{name}.lz4").read_bytes()
            data = lz4block.decompress(packed)
            self.assertEqual((len(data), hashlib.sha256(data).hexdigest()), (size, digest))
            for broken in (packed[:-1], packed[:15]):
                self.assertRaises(lz4block.Lz4Error, lz4block.decompress, broken)
        for position in (3, 9, 13, 17, 21, 100, 3000):
            damaged = bytearray(packed)
            damaged[position] ^= 0x41
            self.assertRaises(lz4block.Lz4Error, lz4block.decompress, bytes(damaged))

    def test_nbt_round_trip(self):
        root = {"a": gen.Byte(-1), "b": 2**31 - 1, "c": 1.5, "d": "台灣", "e": [], "f": [1, "x", {"k": 2}], "g": {"h": [{"i": 1}]}}
        self.assertEqual(reader.parse(gen.nbt(root)), root)
        arrays = reader.parse(gen.nbt({"i": gen.Ints((1, -2, 3)), "l": gen.Longs((1, 2))}), frozenset("l"))
        self.assertEqual((arrays["i"].ints(), arrays["l"]), ((1, -2, 3), None))

    def test_modified_utf8(self):
        raw = b"\x0a\0\0\x08\0\x01s\0\x08\xc0\x80\xed\xa0\xbd\xed\xb8\x80\0"
        self.assertEqual(reader.parse(raw), {"s": "\0\U0001f600"})

    def test_every_truncation_is_an_error(self):
        data = gen.nbt({"x": 1, "list": [{"s": "abc"}, {"t": 2.0}], "arr": gen.Ints((1, 2)), "skip": {"deep": [1, 2, 3]}})
        for skip in (frozenset(), frozenset(("skip", "list", "arr"))):
            for end in range(len(data)):
                with self.assertRaises(reader.NbtError):
                    reader.parse(data[:end], skip)

    def test_deep_nesting(self):
        for depth, ok in ((500, True), (520, False)):
            data = b"\x0a\0\0" + b"\x0a\0\x01n" * depth + b"\0" * (depth + 1)
            for skip in (frozenset(), frozenset("n")):
                if ok:
                    reader.parse(data, skip)
                else:
                    self.assertRaises(reader.NbtError, reader.parse, data, skip)


if __name__ == "__main__":
    unittest.main()
