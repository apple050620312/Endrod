package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import lightcone.config.TestWorlds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.junit.jupiter.api.Test;

/** 合併後，排程的執行順序要和一直在同一個區域時相同。 */
class ScheduledTickMergeTest {

    private static LevelTicks<String> ticks(final String... off) {
        return new LevelTicks<>(chunk -> true, TestWorlds.world(off), true);
    }

    private static void add(final LevelTicks<String> level, final ChunkPos chunk, final List<ScheduledTick<String>> ticks) {
        final LevelChunkTicks<String> container = new LevelChunkTicks<>();
        ticks.forEach(container::schedule);
        level.addContainer(chunk, container);
    }

    private static List<String> run(final LevelTicks<String> level, final long from, final long to) {
        final List<String> order = new ArrayList<>();
        for (long time = from; time <= to; ++time) {
            final long now = time;
            level.tick(time, 65536, (pos, type) -> order.add(now - from + ":" + type));
        }
        return order;
    }

    @Test
    void mergedRegionRunsTicksInTheSameOrderAsOneRegion() {
        final Random random = new Random(20L);
        for (int round = 0; round < 200; ++round) {
            final long timeFrom = random.nextInt(100_000);
            final long timeInto = random.nextInt(100_000);
            final LevelTicks<String> single = ticks();
            final LevelTicks<String> from = ticks();
            final LevelTicks<String> into = ticks();
            long subTick = 0L;

            for (int chunkIndex = 0; chunkIndex < 4; ++chunkIndex) {
                final ChunkPos chunk = new ChunkPos(chunkIndex, 0);
                final boolean moved = chunkIndex < 2;
                final List<ScheduledTick<String>> expected = new ArrayList<>();
                final List<ScheduledTick<String>> split = new ArrayList<>();
                for (int i = 0; i < 12; ++i) {
                    final BlockPos pos = new BlockPos((chunkIndex << 4) + i, 0, 0);
                    final int delay = random.nextInt(3);
                    final TickPriority priority = TickPriority.values()[random.nextInt(TickPriority.values().length)];
                    final long order = subTick++;
                    final String name = chunkIndex + "/" + i + "/" + priority;
                    expected.add(new ScheduledTick<>(name, pos, timeInto + delay, priority, order));
                    split.add(new ScheduledTick<>(name, pos, (moved ? timeFrom : timeInto) + delay, priority, order));
                }
                add(single, chunk, expected);
                add(moved ? from : into, chunk, split);
            }

            from.merge(into, timeInto - timeFrom);
            assertEquals(run(single, timeInto, timeInto + 3), run(into, timeInto, timeInto + 3));
        }
    }

    @Test
    void offsetKeepsWhetherTheChunkWasAlreadySaved() {
        final LevelChunkTicks<String> container = new LevelChunkTicks<>();
        container.schedule(new ScheduledTick<>("a", BlockPos.ZERO, 110L, TickPriority.HIGH, 0L));
        container.pack(100L);
        container.moonrise$clearDirty();

        container.offsetTicks(50L);

        assertFalse(container.moonrise$isDirty(150L), "剛存過，平移後同一個時刻不必再存");
        assertTrue(container.moonrise$isDirty(100L), "剩餘時間已經不同，不可以當成存過");
    }

    @Test
    void mergingDropsWhatTheSettingsTurnOff() {
        for (final boolean keep : new boolean[] {true, false}) {
            final LevelTicks<String> from = keep ? ticks() : ticks("keep-block-tick-priority", "keep-block-tick-save-time");
            final LevelTicks<String> into = ticks();
            final LevelChunkTicks<String> container = new LevelChunkTicks<>();
            container.schedule(new ScheduledTick<>("a", BlockPos.ZERO, 110L, TickPriority.HIGH, 0L));
            container.pack(100L);
            container.moonrise$clearDirty();
            from.addContainer(new ChunkPos(0, 0), container);
            from.merge(into, 50L);
            assertEquals(keep ? TickPriority.HIGH : TickPriority.NORMAL, container.peek().priority());
            assertEquals(!keep, container.moonrise$isDirty(150L));
        }
    }
}
