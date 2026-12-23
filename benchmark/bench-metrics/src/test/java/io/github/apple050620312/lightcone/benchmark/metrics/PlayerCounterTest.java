package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class PlayerCounterTest {

    @Test
    void countsRegionChangesAndStopsAfterLeaving() {
        final VirtualTime time = new VirtualTime();
        final PlayerCounter counter = new PlayerCounter("b0000", time);
        time.setMillis(10L);
        counter.onTick(1L, 0.5, 0.5);
        time.setMillis(60L);
        counter.onTick(2L, 1.5, -0.5);
        counter.onTick(RegionKeys.NONE, 1.5, -0.5);
        counter.onTick(2L, 1.5, -0.5);
        time.setMillis(70L);
        counter.onLeave();
        time.setMillis(90L);
        counter.onLeave();
        counter.onTick(3L, 9.0, 9.0);

        final PlayerCounter.Reading reading = counter.read();
        assertEquals(4L, reading.ticks());
        assertEquals(1, reading.regionChanges());
        assertEquals(2L, reading.regionKey());
        assertEquals(VirtualTime.ORIGIN + 10_000_000L, reading.firstTickNanos());
        assertEquals(VirtualTime.ORIGIN + 70_000_000L, reading.nanos());
        assertTrue(reading.left());
    }

    /** 每次寫入都讓欄位維持固定關係，讀到不同 tick 的欄位就會不成立。 */
    @Test
    void readerNeverSeesHalfWrittenTick() throws InterruptedException {
        final PlayerCounter counter = new PlayerCounter("b0000", System::nanoTime);
        final AtomicBoolean stop = new AtomicBoolean();
        final Thread writer = new Thread(() -> {
            for (long i = 1L; !stop.get(); ++i) {
                counter.onTick(i, i, -i);
            }
        });
        writer.start();
        try {
            long last = 0L;
            final long end = System.nanoTime() + 1_000_000_000L;
            while (System.nanoTime() - end < 0L) {
                final PlayerCounter.Reading reading = counter.read();
                if (reading.ticks() == 0L) {
                    continue;
                }
                assertEquals(reading.ticks(), reading.regionKey());
                assertEquals(reading.ticks() - 1L, reading.regionChanges());
                assertEquals((double) reading.ticks(), reading.x());
                assertEquals((double) -reading.ticks(), reading.z());
                assertTrue(reading.ticks() >= last);
                last = reading.ticks();
            }
            assertTrue(last > 0L);
        } finally {
            stop.set(true);
            writer.join();
        }
    }
}
