package lightcone.metrics;

import java.util.ArrayDeque;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickMetersTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void 沒有資料時回傳預設值() {
        final TickRateWindow window = new TickRateWindow(300 * SECOND, 30);
        assertEquals(20.0, window.averageTps(0L, 20.0));
    }

    @Test
    void 穩定的間隔得到對應的TPS() {
        for (final long start : new long[] {0L, 123_456_789L, -500 * SECOND}) {
            final TickRateWindow window = new TickRateWindow(300 * SECOND, 30);
            long now = start;
            for (int i = 0; i < 20_000; ++i) {
                now += SECOND / 16;
                window.add(now, SECOND / 16, 0L, 0L);
            }
            assertEquals(16.0, window.averageTps(now, 0.0), 1.0E-6);
        }
    }

    @Test
    void 長時間的耗時與忙碌比例() {
        final TickRateWindow window = new TickRateWindow(300 * SECOND, 30);
        assertEquals(0.0, window.averageBusy(0L));
        assertEquals(0.0, window.busyShare(0L));
        for (int i = 1; i <= 2_000; ++i) {
            window.add(i * SECOND / 20, SECOND / 20, SECOND / 200, SECOND / 400);
        }
        assertEquals(SECOND * 3 / 400.0, window.averageBusy(100 * SECOND), 1.0E-6);
        // 只有 100 秒的資料，和逐 tick 的統計一樣除以整個視窗；tick 之間的工作不算
        assertEquals(10.0 / 300.0, window.busyShare(100 * SECOND), 1.0E-9);
    }

    @Test
    void 超出視窗的資料不列入() {
        final TickRateWindow window = new TickRateWindow(300 * SECOND, 30);
        window.add(0L, SECOND, 0L, 0L);
        assertEquals(1.0, window.averageTps(299 * SECOND, -1.0));
        assertEquals(-1.0, window.averageTps(300 * SECOND, -1.0));
    }

    @Test
    void 和保留逐tick資料的結果相差不超過一格() {
        final Random random = new Random(20261222L);
        final long span = 300 * SECOND;
        final TickRateWindow window = new TickRateWindow(span, 30);
        final ArrayDeque<long[]> exact = new ArrayDeque<>();
        long now = 0L;
        for (int i = 0; i < 40_000; ++i) {
            // 前半段慢慢變差，後半段恢復，讓視窗內的 TPS 持續改變
            final double load = i < 20_000 ? i / 20_000.0 : (40_000 - i) / 20_000.0;
            final long interval = (long)(SECOND / 20 * (1.0 + 2.0 * load * random.nextDouble()));
            now += interval;
            window.add(now, interval, 0L, 0L);
            exact.add(new long[] {now, interval});
            while (now - exact.peekFirst()[0] > span) {
                exact.pollFirst();
            }
            if (i % 997 == 0 && now > span) {
                long sum = 0L;
                for (final long[] tick : exact) {
                    sum += tick[1];
                }
                final double expected = exact.size() / (sum / 1.0E9);
                assertEquals(expected, window.averageTps(now, 0.0), expected * 0.02);
            }
        }
    }

    @Test
    void 玩家TPS只看完整經過的秒數() {
        final TickMeter meter = new TickMeter(0L);
        assertEquals(-1.0, meter.ticksPerSecond(SECOND / 2, 5));
        for (int i = 0; i < 20 * 10 + 7; ++i) {
            meter.tick(i * (SECOND / 20));
        }
        final long now = 10 * SECOND + 7 * (SECOND / 20);
        assertEquals(20.0, meter.ticksPerSecond(now, 5));
        assertEquals(20.0, meter.ticksPerSecond(now, 60));
    }

    @Test
    void 區域停住時TPS下降而且看得出多久沒有tick() {
        final TickMeter meter = new TickMeter(0L);
        for (int i = 0; i < 100; ++i) {
            meter.tick(i * (SECOND / 20));
        }
        final long now = 9 * SECOND;
        assertEquals(20.0 / 5.0, meter.ticksPerSecond(now, 5), 1.0E-9);
        assertEquals(0.0, meter.ticksPerSecond(20 * SECOND, 5));
        assertEquals(now - 99 * (SECOND / 20), meter.nanosSinceLastTick(now));
    }

    @Test
    void 格子重複使用時不會混入舊資料() {
        final TickMeter meter = new TickMeter(-7 * SECOND);
        final Random random = new Random(5L);
        final int seconds = 1_000;
        final int[] expected = new int[seconds + 1];
        for (int second = 1; second <= seconds; ++second) {
            // 有些秒數完全沒有 tick
            expected[second] = random.nextInt(4) == 0 ? 0 : random.nextInt(25);
            for (int i = 0; i < expected[second]; ++i) {
                meter.tick(-7 * SECOND + (second - 1) * SECOND + i * (SECOND / 25));
            }
            final int span = Math.min(second, 1 + random.nextInt(TickMeter.MAX_SECONDS));
            int sum = 0;
            for (int k = second - span + 1; k <= second; ++k) {
                sum += expected[k];
            }
            assertEquals((double)sum / span, meter.ticksPerSecond(-7 * SECOND + second * SECOND, span), 1.0E-9);
        }
    }

    @Test
    void 不接受超出範圍的參數() {
        assertThrows(IllegalArgumentException.class, () -> new TickRateWindow(10L, 0));
        final TickMeter meter = new TickMeter(0L);
        assertThrows(IllegalArgumentException.class, () -> meter.ticksPerSecond(0L, TickMeter.MAX_SECONDS + 1));
        assertTrue(meter.nanosSinceLastTick(-5L) == 0L);
    }
}
