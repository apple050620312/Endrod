package io.github.apple050620312.lightcone.benchmark.scenario;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScenarioPlanTest {

    @ParameterizedTest
    @CsvSource({"S1b,0", "S1b,1", "S1b,2", "S2,0", "S3,0", "S3,1", "S3,2", "S8,0"})
    void layoutIsReproducibleAndConsistent(final String id, final int variant) {
        final ScenarioPlan plan = new ScenarioPlan(Fixtures.scenario(id, variant));
        assertEquals(plan.expectedSha256(), new ScenarioPlan(Fixtures.scenario(id, variant)).expectedSha256());
        final Map<BlockPos, String> blocks = blocks(plan);
        for (final ChunkPlan chunk : plan.chunks()) {
            chunk.expected().keySet().forEach(pos -> assertTrue(pos.x() >> 4 == chunk.chunkX() && pos.z() >> 4 == chunk.chunkZ()));
        }
        for (final Scenario.Step step : plan.scenario().steps()) {
            for (int g = 0; g < plan.scenario().groups().size(); ++g) {
                final int center = plan.centerChunkX(g, step);
                for (int i = 0; i < plan.scenario().groups().get(g).players(); ++i) {
                    // 身體寬 0.6 格，站在整數座標上會碰到四格
                    final Position at = ScenarioPlan.playerPosition(center, i);
                    for (int d = 0; d < 4; ++d) {
                        final BlockPos feet = new BlockPos((int) at.x() - (d & 1), (int) at.y(), (int) at.z() - (d >> 1));
                        assertEquals(ChunkPlan.AIR, blocks.get(feet), "玩家卡在方塊裡：" + feet);
                        assertEquals(ChunkPlan.FLOOR, blocks.get(feet.offset(0, -1, 0)));
                    }
                }
                if (plan.scenario().rigs() != null && g < 2) {
                    final int toward = plan.scenario().rigs().towardOtherChunks();
                    assertEquals(g == 0 ? center + toward : center - toward, plan.rigs(g, center).chunkX());
                } else {
                    assertNull(plan.rigs(g, center));
                }
            }
        }
    }

    @Test
    void mobsAreEvenlySpreadOnFreeGround() {
        final ScenarioPlan plan = new ScenarioPlan(Fixtures.scenario("S2", 0));
        final Map<BlockPos, String> blocks = blocks(plan);
        final int[] counts = plan.mobCounts(plan.scenario().steps().getLast());
        assertArrayEquals(new int[] {10000, 2500, 12500}, counts);
        final Map<Long, Integer> perChunk = new HashMap<>();
        for (int type = 0; type < counts.length; ++type) {
            for (int i = 0; i < counts[type]; ++i) {
                final Position at = plan.mob(0, type, i, 0).at();
                assertEquals(ChunkPlan.AIR, blocks.get(new BlockPos((int) Math.floor(at.x()), (int) at.y(), (int) Math.floor(at.z()))));
                assertTrue(at.x() > -63 && at.x() < 79 && at.z() > -63 && at.z() < 79);
                perChunk.merge((long) at.chunkX() << 32 | at.chunkZ() & 0xFFFFFFFFL, 1, Integer::sum);
            }
        }
        assertEquals(81, perChunk.size());
        assertTrue(perChunk.values().stream().allMatch(n -> n >= 306 && n <= 312), perChunk.values().toString());
        final long beds = blocks.values().stream().filter(b -> b.contains("part=foot")).count();
        assertEquals(2500, beds);
    }

    @Test
    void mobLayoutMovesWithTheGroupAndDependsOnSeed() {
        final ScenarioPlan plan = new ScenarioPlan(Fixtures.scenario("S1b", 0));
        final MobSpec near = plan.mob(1, 0, 7, 16);
        final MobSpec far = plan.mob(1, 0, 7, 128);
        assertEquals(near.at().x() + 112 * 16, far.at().x());
        assertEquals(near.at().z(), far.at().z());
        final JsonObject other = Fixtures.resolved("S1b", 0);
        other.addProperty("seed", 1);
        final ScenarioPlan reseeded = new ScenarioPlan(Scenario.parse(other.toString()));
        assertNotEquals(
            java.util.stream.IntStream.range(0, 20).mapToObj(i -> plan.mob(0, 0, i, 0)).toList(),
            java.util.stream.IntStream.range(0, 20).mapToObj(i -> reseeded.mob(0, 0, i, 0)).toList());
    }

    @Test
    void remainderGoesToTheFirstType() {
        final List<Scenario.MixEntry> mix = List.of(new Scenario.MixEntry("a", 40), new Scenario.MixEntry("b", 10), new Scenario.MixEntry("c", 50));
        assertArrayEquals(new int[] {4, 0, 4}, AreaPlan.allocate(mix, 8));
        assertArrayEquals(new int[] {1, 0, 0}, AreaPlan.allocate(mix, 1));
    }

    @Test
    void tooManyWorkstationsAreRejected() {
        final JsonObject json = Fixtures.resolved("S2", 0);
        Fixtures.params(json).getAsJsonObject("mobLoad").addProperty("villagersPerPoiSet", 1);
        final Scenario scenario = Scenario.parse(json.toString());
        assertThrows(IllegalArgumentException.class, () -> new ScenarioPlan(scenario));
    }

    @Test
    void hashIgnoresMovingPartsOnly() {
        assertEquals("minecraft:repeater[delay=2,facing=west]", ChunkPlan.normalize("minecraft:repeater[powered=true,locked=false,facing=west,delay=2]"));
        assertEquals("minecraft:hopper[facing=east]", ChunkPlan.normalize("minecraft:hopper[enabled=false,facing=east]"));
        final ChunkPlan chunk = new ScenarioPlan(Fixtures.scenario("S8", 0)).chunks().getFirst();
        final Map<BlockPos, String> world = new HashMap<>(chunk.expected());
        final ChunkPlan.Scan clean = chunk.scan((x, y, z) -> world.get(new BlockPos(x, y, z)));
        assertNull(clean.difference());
        world.put(world.keySet().iterator().next(), "minecraft:dirt");
        final ChunkPlan.Scan dirty = chunk.scan((x, y, z) -> world.get(new BlockPos(x, y, z)));
        assertNotNull(dirty.difference());
        assertNotEquals(clean.digest(), dirty.digest());
    }

    @Test
    void positionToleranceFollowsMovement() {
        final Position anchor = new Position(4, -60, 4);
        final ScenarioPlan stand = new ScenarioPlan(Fixtures.scenario("S8", 0));
        assertEquals(5.0, stand.playerOffset(new Position(7, -60, 8), anchor), 1e-9);
        final JsonObject json = Fixtures.resolved("S1b", 0);
        Fixtures.params(json).add("movement", Json.parseObject("{\"mode\":\"square\",\"sideBlocks\":48,\"blocksPerTick\":0.2}"));
        final ScenarioPlan square = new ScenarioPlan(Scenario.parse(json.toString()));
        assertEquals(0.0, square.playerOffset(new Position(52, -60, 30), anchor), 1e-9);
        assertEquals(24.0, square.playerOffset(new Position(28, -60, 28), anchor), 1e-9);
        assertEquals(3.0, square.playerOffset(new Position(1, -60, 10), anchor), 1e-9);
    }

    static Map<BlockPos, String> blocks(final ScenarioPlan plan) {
        return plan.chunks().stream().flatMap(c -> c.expected().entrySet().stream()).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
