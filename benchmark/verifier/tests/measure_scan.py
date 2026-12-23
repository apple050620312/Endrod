"""量測掃描 1,000 個區塊的時間：python tests/measure_scan.py [壓縮方式 1～4]

每個區塊有 24 個 section，方塊與生物群系使用隨機索引，大小接近實際世界；另有相同數量的 entities 區塊。
"""

import copy
import json
import random
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT), str(Path(__file__).parent)]

import savegen as gen  # noqa: E402
from lightcone_verifier.findings import Findings  # noqa: E402
from lightcone_verifier.world import Scanner  # noqa: E402

CHUNKS = 1000


def main() -> None:
    kind = int(sys.argv[1]) if len(sys.argv) > 1 else 2
    rng = random.Random(1)
    sections = []
    for y in range(-4, 20):
        filled = y < 5
        palette = [{"id": f"minecraft:block_{i}", "properties": {"axis": "y"}} for i in range(14 if filled else 1)]
        states = {"palette": palette}
        if filled:
            states["data"] = gen.Longs(rng.getrandbits(62) & rng.getrandbits(62) for _ in range(256))
        sections.append({"Y": gen.Byte(y), "block_states": states, "biomes": {"palette": ["minecraft:plains"]}})
    params = json.loads((ROOT.parent / "contract/scenarios/S8.default.json").read_text(encoding="utf-8"))["params"]
    save = gen.Save(copy.deepcopy(params))
    save.nether = {}
    numbers = iter(range(100000, 200000))
    for x in range(40):
        for z in range(-12, 13):
            chunk = save.region.setdefault((x, z), gen.region_chunk(x, z))
            chunk["sections"] = sections
            for i in range(3):
                save.add_entity(gen.entity("husk", gen.uuid_text(next(numbers)), x * 16 + i, 64, z * 16 + 8, Health=20.0, equipment={}))
    save.region = {c: root for c, root in save.region.items() if 0 <= c[0] < 40}
    save.entities = {c: root for c, root in save.entities.items() if 0 <= c[0] < 40}
    assert len(save.region) == CHUNKS
    save.kind = kind
    with tempfile.TemporaryDirectory() as folder:
        world = save.write(Path(folder) / "world")
        size = sum(p.stat().st_size for p in world.rglob("*.mca")) / 1e6
        times = []
        for _ in range(3):
            started = time.perf_counter()
            scan = Scanner(world, {gen.IRON, gen.GOLD}, Findings()).run()
            times.append(time.perf_counter() - started)
        print(f"壓縮方式 {kind}：{scan.chunks}，{len(scan.entities)} 個實體，{size:.1f} MB，{', '.join(f'{t:.2f}' for t in times)} 秒")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
