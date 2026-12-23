package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.BiConsumer;

/**
 * 一組玩家周圍的生物區：床與工作站、圍牆，以及每隻生物的起始位置。
 * 內部座標都相對於中心區塊，所以整區可以搬到任何距離而內容不變。
 */
final class AreaPlan {

    private static final int WALL_HEIGHT = 3;
    private static final int POI_COLUMNS = 4;
    private static final int POI_ROWS = 8;

    /** 相對於中心區塊起點的方塊座標。 */
    private record Cell(int x, int z) {}

    private final Scenario.Mobs mobs;
    private final long seed;
    private final int radius;
    private final List<Cell> chunks = new ArrayList<>();
    private final List<Cell> poi = new ArrayList<>();
    private final List<List<Cell>> free = new ArrayList<>();

    AreaPlan(final Scenario.Mobs mobs, final long seed, final int maxCount) {
        this.mobs = mobs;
        this.seed = seed;
        this.radius = (mobs.spreadChunks() - 1) / 2;
        for (int z = -this.radius; z <= this.radius; ++z) {
            for (int x = -this.radius; x <= this.radius; ++x) {
                this.chunks.add(new Cell(x, z));
            }
        }
        shuffle(this.chunks, new SplittableRandom(seed));
        this.placePoi(poiSets(mobs, maxCount));
        final Set<Cell> used = new HashSet<>();
        for (final Cell set : this.poi) {
            for (int dx = 0; dx < 3; ++dx) {
                used.add(new Cell(set.x() + dx, set.z()));
            }
        }
        final int min = -this.radius * 16;
        final int max = this.radius * 16 + 15;
        for (final Cell chunk : this.chunks) {
            final List<Cell> cells = new ArrayList<>();
            for (int z = chunk.z() * 16; z < chunk.z() * 16 + 16; ++z) {
                for (int x = chunk.x() * 16; x < chunk.x() * 16 + 16; ++x) {
                    // 緊貼圍牆時，身體較寬的生物會卡進牆裡再穿過去
                    if (x > min && x < max && z > min && z < max && !used.contains(new Cell(x, z))) {
                        cells.add(new Cell(x, z));
                    }
                }
            }
            this.free.add(cells);
        }
    }

    static int[] allocate(final List<Scenario.MixEntry> mix, final int total) {
        final int[] out = new int[mix.size()];
        int rest = total;
        for (int i = 0; i < out.length; ++i) {
            out[i] = (int) ((long) total * mix.get(i).weightPct() / 100L);
            rest -= out[i];
        }
        out[0] += rest;
        return out;
    }

    static int poiSets(final Scenario.Mobs mobs, final int total) {
        if (mobs.villagersPerPoiSet() == 0) {
            return 0;
        }
        final int[] counts = allocate(mobs.mix(), total);
        for (int i = 0; i < counts.length; ++i) {
            if (mobs.mix().get(i).type().equals(Scenario.VILLAGER)) {
                return Math.ceilDiv(counts[i], mobs.villagersPerPoiSet());
            }
        }
        return 0;
    }

    int radius() {
        return this.radius;
    }

    void blocks(final int centerChunkX, final BiConsumer<BlockPos, String> out) {
        final int y = ChunkPlan.GROUND_Y + 1;
        final int originX = centerChunkX * 16;
        for (final Cell set : this.poi) {
            out.accept(new BlockPos(originX + set.x(), y, set.z()), "minecraft:white_bed[facing=east,occupied=false,part=foot]");
            out.accept(new BlockPos(originX + set.x() + 1, y, set.z()), "minecraft:white_bed[facing=east,occupied=false,part=head]");
            out.accept(new BlockPos(originX + set.x() + 2, y, set.z()), "minecraft:fletching_table");
        }
        if (!this.mobs.walled()) {
            return;
        }
        final int min = -this.radius * 16 - 1;
        final int max = this.radius * 16 + 16;
        for (int h = 0; h < WALL_HEIGHT; ++h) {
            for (int i = min; i <= max; ++i) {
                out.accept(new BlockPos(originX + i, y + h, min), RigPlan.CONDUCTOR);
                out.accept(new BlockPos(originX + i, y + h, max), RigPlan.CONDUCTOR);
                out.accept(new BlockPos(originX + min, y + h, i), RigPlan.CONDUCTOR);
                out.accept(new BlockPos(originX + max, y + h, i), RigPlan.CONDUCTOR);
            }
        }
    }

    /** 第 {@code typeIndex} 種的第 {@code ordinal} 隻。結果和總數無關，所以增減生物時留下的不用移動。 */
    MobSpec mob(final int groupIndex, final int typeIndex, final int ordinal, final int centerChunkX) {
        final int slot = (int) ((ordinal + (long) typeIndex * this.chunks.size() / this.mobs.mix().size()) % this.chunks.size());
        final long mixed = ((groupIndex * 31L + typeIndex) << 32 | ordinal) * 0x9E3779B97F4A7C15L;
        final SplittableRandom random = new SplittableRandom(this.seed ^ mixed);
        final List<Cell> cells = this.free.get(slot);
        final Cell cell = cells.get(random.nextInt(cells.size()));
        final Position at = new Position(centerChunkX * 16 + cell.x() + 0.5, ChunkPlan.GROUND_Y + 1, cell.z() + 0.5);
        return new MobSpec(this.mobs.mix().get(typeIndex).type(), at, random.nextInt(360));
    }

    private void placePoi(final int sets) {
        final List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < POI_COLUMNS * POI_ROWS; ++i) {
            slots.add(i);
        }
        shuffle(slots, new SplittableRandom(this.seed + 1L));
        for (final int slot : slots) {
            final int x = slot % POI_COLUMNS * 4;
            final int z = slot / POI_COLUMNS * 2 + 1;
            for (final Cell chunk : this.chunks) {
                if (this.poi.size() == sets) {
                    return;
                }
                // 中心區塊的 3～10 是玩家站的地方
                final boolean players = chunk.x() == 0 && chunk.z() == 0 && x + 2 >= 3 && x <= 10 && z >= 3 && z <= 10;
                if (!players) {
                    this.poi.add(new Cell(chunk.x() * 16 + x, chunk.z() * 16 + z));
                }
            }
        }
        if (this.poi.size() < sets) {
            throw new IllegalArgumentException("需要 " + sets + " 組床與工作站，範圍內只放得下 " + this.poi.size() + " 組");
        }
    }

    private static <T> void shuffle(final List<T> list, final SplittableRandom random) {
        for (int i = list.size() - 1; i > 0; --i) {
            final int j = random.nextInt(i + 1);
            final T moved = list.set(i, list.get(j));
            list.set(j, moved);
        }
    }
}
