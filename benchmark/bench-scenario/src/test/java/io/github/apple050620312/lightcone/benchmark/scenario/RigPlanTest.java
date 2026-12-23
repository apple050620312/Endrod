package io.github.apple050620312.lightcone.benchmark.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RigPlanTest {

    @Test
    void everyPeriodProducesExactlyOneEdgePerPeriod() {
        for (int period = 8; period <= 200; period += 2) {
            assertEquals(period, IntStream.of(RigPlan.delays(period)).sum() * 2);
            assertTrue(IntStream.of(RigPlan.delays(period)).allMatch(d -> d >= 1 && d <= 4));
            final Map<BlockPos, String> blocks = new HashMap<>();
            final RigPlan plan = RigPlan.create(new Scenario.Rigs(1, period, 1, 8, "minecraft:iron_ingot", 128, 3, 16), "siteA", 3, blocks::put);
            final List<Integer> edges = simulate(plan.clocks().getFirst(), blocks, period * 12);
            for (int i = 1; i < edges.size(); ++i) {
                assertEquals(period, edges.get(i) - edges.get(i - 1), "週期 " + period + "：" + edges);
            }
            assertTrue(edges.size() >= 11, "週期 " + period + " 停住了：" + edges);
        }
    }

    @Test
    void largestRigFitsInOneChunkWithoutOverlap() {
        final ChunkPlan chunk = new ChunkPlan(-2, 0);
        final RigPlan plan = RigPlan.create(new Scenario.Rigs(16, 200, 16, 8, "minecraft:iron_ingot", 128, 3, 64), "siteB", -2, (pos, data) -> {
            assertEquals(-2, pos.x() >> 4);
            assertEquals(0, pos.z() >> 4);
            assertTrue(pos.y() >= ChunkPlan.GROUND_Y + 64);
            assertFalse(chunk.occupied(pos), "重疊：" + pos);
            chunk.put(pos, data);
        });
        assertEquals(32, plan.size());
        assertEquals("clock-siteB-03", plan.clocks().get(3).rigId());
        assertEquals("hopper-siteB-15", plan.hoppers().get(15).rigId());
    }

    /** 只模擬中繼器：輸入改變後延遲固定 tick 才反應，太短的脈衝會被拉長到自己的延遲。 */
    private static List<Integer> simulate(final RigPlan.Clock clock, final Map<BlockPos, String> blocks, final int ticks) {
        record Repeater(BlockPos input, BlockPos output, int delay) {}
        final Map<BlockPos, Repeater> repeaters = new HashMap<>();
        blocks.forEach((pos, data) -> {
            if (data.contains("repeater")) {
                final int dx = data.contains("facing=west") ? -1 : data.contains("facing=east") ? 1 : 0;
                final int dz = data.contains("facing=north") ? -1 : data.contains("facing=south") ? 1 : 0;
                repeaters.put(pos, new Repeater(pos.offset(dx, 0, dz), pos.offset(-dx, 0, -dz), 2 * (data.charAt(data.indexOf("delay=") + 6) - '0')));
            }
        });
        final Map<BlockPos, Boolean> on = new HashMap<>();
        final Map<BlockPos, Integer> due = new HashMap<>();
        repeaters.keySet().forEach(pos -> on.put(pos, false));
        final List<Integer> edges = new ArrayList<>();
        for (int t = 0; t < ticks; ++t) {
            final boolean kick = t < clock.pulseTicks();
            final int now = t;
            final java.util.function.Predicate<BlockPos> input = pos -> {
                final BlockPos from = repeaters.get(pos).input();
                if (repeaters.containsKey(from)) {
                    return on.get(from);
                }
                return from.equals(clock.starter()) && kick
                    || repeaters.entrySet().stream().anyMatch(e -> e.getValue().output().equals(from) && on.get(e.getKey()));
            };
            final Runnable schedule = () -> repeaters.forEach((pos, r) -> {
                if (!due.containsKey(pos) && on.get(pos) != input.test(pos)) {
                    due.put(pos, now + r.delay());
                }
            });
            schedule.run();
            for (final BlockPos pos : due.entrySet().stream().filter(e -> e.getValue() == now).map(Map.Entry::getKey).sorted().toList()) {
                due.remove(pos);
                if (on.get(pos)) {
                    on.put(pos, input.test(pos));
                } else {
                    on.put(pos, true);
                    if (pos.equals(clock.output())) {
                        edges.add(t);
                    }
                }
                schedule.run();
            }
        }
        return edges;
    }
}
