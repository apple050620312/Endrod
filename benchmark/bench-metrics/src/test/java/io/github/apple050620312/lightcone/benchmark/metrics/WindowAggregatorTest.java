package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WindowAggregatorTest {

    private static final long MS = 1_000_000L;
    private static final long R1 = RegionKeys.of(0, 1L);
    private static final long R2 = RegionKeys.of(0, 2L);

    private final VirtualTime time = new VirtualTime();
    private final FakeRegions regions = new FakeRegions();
    private final PlayerRegistry registry = new PlayerRegistry();
    private final TickLog log = new TickLog();
    private final WindowAggregator aggregator =
        new WindowAggregator(this.regions, this.registry, this.log, this.time);

    /** 在指定時間結束一個 tick。 */
    private void tick(final long atMs, final long key, final long durationMs, final PlayerCounter... players) {
        this.time.setMillis(atMs);
        final FakeRegions.Region region = this.regions.regions.get(key);
        if (region != null) {
            ++region.tick;
        }
        for (final PlayerCounter player : players) {
            player.onTick(key, 0.0, 0.0);
        }
        this.log.record(key, this.time.getAsLong(), durationMs * MS);
    }

    private PlayerCounter join(final String name) {
        final PlayerCounter counter = new PlayerCounter(name, this.time);
        this.registry.add(counter);
        return counter;
    }

    private void poll(final long atMs) {
        this.time.setMillis(atMs);
        this.aggregator.poll();
    }

    private WindowResult finish(final long atMs) {
        this.time.setMillis(atMs);
        this.aggregator.boundary();
        this.time.setMillis(atMs + 20L);
        return this.aggregator.settle();
    }

    @Test
    void longTickBelongsToTheWindowInWhichItEnds() {
        final FakeRegions.Region region = this.regions.add(R1);
        final PlayerCounter player = this.join("b0000");
        this.tick(10L, R1, 1L, player);
        this.time.setMillis(100L);
        this.aggregator.begin();
        ++region.tick; // 伺服器的計數在 tick 開始時就增加
        final WindowResult first = this.finish(5100L);
        this.time.setMillis(7000L);
        player.onTick(R1, 0.0, 0.0);
        this.log.record(R1, this.time.getAsLong(), 6900L * MS);
        final WindowResult second = this.finish(10100L);

        assertEquals(0L, first.regions().getFirst().ticks());
        assertNull(first.regions().getFirst().util());
        assertEquals(0L, first.players().getFirst().ticks());
        assertEquals(5000L * MS, first.players().getFirst().nanos());
        assertEquals(R1, first.players().getFirst().regionKey());
        assertArrayEquals(new long[] {6900L * MS}, second.regions().getFirst().samples());
        assertEquals(1.0, second.regions().getFirst().util());
        assertEquals(1L, second.players().getFirst().ticks());
        assertNull(first.problem());
        assertNull(second.problem());
    }

    @Test
    void partlyVisibleRegionOnlyCountsTicksBetweenItsSnapshots() {
        this.regions.add(R1);
        this.aggregator.begin();
        this.regions.add(R2).players = 3;
        this.tick(400L, R2, 7L); // 第一次快照之前
        this.poll(500L);
        this.tick(600L, R2, 5L);
        this.regions.add(R2).players = 1;
        this.poll(1000L);
        this.tick(1100L, R2, 9L); // 最後一次快照之後
        this.regions.regions.remove(R2);
        this.poll(1500L);
        final WindowResult result = this.finish(5000L);

        final RegionRow row = result.regions().get(1);
        assertEquals(R2, row.regionKey());
        assertEquals(1L, row.ticks());
        assertEquals(500L * MS, row.nanos());
        assertEquals(3, row.players());
        assertArrayEquals(new long[] {5L * MS}, row.samples());
        assertTrue(row.isNew() && row.isGone());
        assertEquals(2L, result.clippedTicks());
        assertEquals(16L * MS, result.clippedNanos());
    }

    @Test
    void regionGoneAfterTheBoundaryIsReportedOnceInTheNextWindow() {
        this.regions.add(R1);
        this.aggregator.begin();
        final WindowResult first = this.finish(5000L);
        this.regions.regions.clear();
        final WindowResult second = this.finish(10000L);
        final WindowResult third = this.finish(15000L);

        assertFalse(first.regions().getFirst().isGone());
        final RegionRow row = second.regions().getFirst();
        assertTrue(row.isGone() && !row.isNew());
        assertEquals(0L, row.nanos());
        assertTrue(third.regions().isEmpty());
    }

    @Test
    void tickPublishedAfterSettlingMovesToTheNextWindow() {
        this.regions.add(R1);
        this.aggregator.begin();
        final WindowResult first = this.finish(5000L);
        // 邊界之前就結束，但寫進緩衝的時間晚於彙整
        this.log.record(R1, VirtualTime.ORIGIN + 4999L * MS, 3L * MS);
        final WindowResult second = this.finish(10000L);

        assertEquals(0L, first.regions().getFirst().ticks());
        assertEquals(1L, second.regions().getFirst().ticks());
        assertEquals(0L, second.clippedTicks());
    }

    @Test
    void playerWindowStartsAtFirstTickAndEndsWhenLeaving() {
        this.regions.add(R1);
        this.aggregator.begin();
        final PlayerCounter player = this.join("b0001");
        this.join("b0002"); // 從來沒有 tick 過，不應該出現
        for (long at = 2000L; at <= 3000L; at += 100L) {
            this.tick(at, R1, 1L, player);
        }
        this.time.setMillis(3050L);
        player.onLeave();
        final WindowResult first = this.finish(5000L);
        final WindowResult second = this.finish(10000L);

        assertEquals(1, first.players().size());
        assertEquals(10L, first.players().getFirst().ticks());
        assertEquals(1050L * MS, first.players().getFirst().nanos());
        assertTrue(second.players().isEmpty());
    }

    @Test
    void rejoiningInTheSameWindowProducesOneRow() {
        this.regions.add(R1);
        this.regions.add(R2);
        this.aggregator.begin();
        final PlayerCounter before = this.join("b0001");
        this.tick(100L, R1, 1L, before);
        this.tick(200L, R1, 1L, before);
        before.onLeave();
        final PlayerCounter after = this.join("b0001");
        this.tick(1000L, R2, 1L, after);
        this.tick(1100L, R2, 1L, after);
        this.tick(1200L, R2, 1L, after);
        final WindowResult result = this.finish(5000L);

        assertEquals(1, result.players().size());
        final PlayerRow row = result.players().getFirst();
        assertEquals(3L, row.ticks());
        assertEquals(4100L * MS, row.nanos());
        assertEquals(R2, row.regionKey());
    }

    @Test
    void regionMissedBySnapshotsIsAddedForThePlayer() {
        this.regions.add(R1);
        this.aggregator.begin();
        final PlayerCounter player = this.join("b0000");
        this.tick(100L, R2, 1L, player);
        final WindowResult result = this.finish(5000L);

        final RegionRow row = result.regions().get(1);
        assertEquals(R2, row.regionKey());
        assertEquals(0L, row.ticks());
        assertEquals(0L, row.nanos());
        assertFalse(row.isNew() || row.isGone()); // 不算進出現與消失的次數
    }

    @Test
    void missingTickEventsAreReported() {
        this.regions.add(R1);
        this.aggregator.begin();
        this.regions.add(R1).tick += 100L;
        assertNotNull(this.finish(5000L).problem());
    }

    @Test
    void playerOutsideAnyRegionIsReported() {
        this.regions.add(R1);
        this.aggregator.begin();
        this.join("b0000").onTick(RegionKeys.NONE, 0.0, 0.0);
        assertNotNull(this.finish(5000L).problem());
    }
}
