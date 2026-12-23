package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 由參數與種子算出的全部布置，和伺服器種類無關。 */
public final class ScenarioPlan {

    private record ChunkKey(int x, int z) {}

    private final Scenario scenario;
    private final AreaPlan area;
    private final List<ChunkPlan> chunks;
    /** 「組別編號:中心區塊」→ 裝置。 */
    private final Map<String, RigPlan> rigs = new HashMap<>();

    public ScenarioPlan(final Scenario scenario) {
        this.scenario = scenario;
        this.area = new AreaPlan(scenario.mobs(), scenario.seed(), scenario.steps().stream().mapToInt(Scenario.Step::entityCount).max().orElseThrow());
        final Map<ChunkKey, ChunkPlan> map = new HashMap<>();
        for (int g = 0; g < scenario.groups().size(); ++g) {
            final int group = g;
            this.scenario.steps().stream().map(step -> this.centerChunkX(group, step)).distinct().forEach(center -> this.placeGroup(map, group, center));
        }
        if (scenario.churn() != null) {
            for (final int offset : scenario.churn().bridgeOffsetsChunks()) {
                chunk(map, scenario.offsetChunks() + offset, 0).requireFloor();
            }
        }
        this.chunks = map.values().stream().sorted(Comparator.comparingInt(ChunkPlan::chunkX).thenComparingInt(ChunkPlan::chunkZ)).toList();
    }

    private void placeGroup(final Map<ChunkKey, ChunkPlan> map, final int group, final int center) {
        final java.util.function.BiConsumer<BlockPos, String> out = (pos, data) -> chunk(map, pos.x() >> 4, pos.z() >> 4).put(pos, data);
        final int radius = this.hasMobs(group) ? this.area.radius() : 0;
        for (int x = -radius; x <= radius; ++x) {
            for (int z = -radius; z <= radius; ++z) {
                chunk(map, center + x, z).requireFloor();
            }
        }
        if (this.hasMobs(group)) {
            this.area.blocks(center, out);
        }
        if (this.scenario.rigs() != null && group < 2) {
            final int toward = this.scenario.rigs().towardOtherChunks();
            this.rigs.put(group + ":" + center, RigPlan.create(this.scenario.rigs(), this.scenario.groups().get(group).name(),
                group == 0 ? center + toward : center - toward, out));
        }
    }

    private static ChunkPlan chunk(final Map<ChunkKey, ChunkPlan> map, final int x, final int z) {
        return map.computeIfAbsent(new ChunkKey(x, z), k -> new ChunkPlan(k.x(), k.z()));
    }

    public Scenario scenario() {
        return this.scenario;
    }

    public List<ChunkPlan> chunks() {
        return this.chunks;
    }

    /** 依規畫算出的雜湊，布置正確時和實際掃描的結果相同。 */
    String expectedSha256() {
        final List<String> digests = new ArrayList<>();
        for (final ChunkPlan chunk : this.chunks) {
            final Map<BlockPos, String> expected = chunk.expected();
            digests.add(chunk.scan((x, y, z) -> expected.get(new BlockPos(x, y, z))).digest());
        }
        return ChunkPlan.combine(digests);
    }

    /** 第三組（shuttle）平常站在第一組的位置。 */
    int centerChunkX(final int group, final Scenario.Step step) {
        return this.scenario.offsetChunks() + (group == 1 ? step.separationChunks() : 0);
    }

    boolean hasMobs(final int group) {
        return switch (this.scenario.id()) {
            case "S1b", "S8" -> group < 2;
            default -> group == 0;
        };
    }

    int[] mobCounts(final Scenario.Step step) {
        return AreaPlan.allocate(this.scenario.mobs().mix(), step.entityCount());
    }

    MobSpec mob(final int group, final int typeIndex, final int ordinal, final int center) {
        return this.area.mob(group, typeIndex, ordinal, center);
    }

    /** 沒有裝置的情境或組別回傳 {@code null}。 */
    RigPlan rigs(final int group, final int center) {
        return this.rigs.get(group + ":" + center);
    }

    static Position playerPosition(final int centerChunkX, final int indexInGroup) {
        return new Position(centerChunkX * 16 + 4 + 2 * (indexInGroup % 4), ChunkPlan.GROUND_Y + 1, 4 + 2 * (indexInGroup / 4));
    }

    /** 到預定位置的距離。走方形時，路徑上的任何一點都算預定位置。 */
    double playerOffset(final Position actual, final Position anchor) {
        final int side = this.scenario.movement().sideBlocks();
        final double x = actual.x() - anchor.x();
        final double z = actual.z() - anchor.z();
        final double dx = x - Math.clamp(x, 0.0, side);
        final double dz = z - Math.clamp(z, 0.0, side);
        final double inside = dx == 0.0 && dz == 0.0 ? Math.min(Math.min(x, side - x), Math.min(z, side - z)) : 0.0;
        return new Position(dx, actual.y() - anchor.y(), dz).distance(new Position(0, 0, 0)) + inside;
    }
}
