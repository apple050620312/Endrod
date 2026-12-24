package lightcone.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import ca.spottedleaf.common.time.TickData;
import ca.spottedleaf.common.time.TickTime;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 固定格數的統計和逐 tick 的 {@link TickData} 對照。 */
class TickRateWindowTest {

    private static final long INTERVAL = 50_000_000L;
    private static final long WINDOW = TimeUnit.MINUTES.toNanos(5L);

    private final TickRateWindow window = new TickRateWindow(WINDOW, 30);
    private final TickData exact = new TickData(WINDOW);
    private long now;
    private long previous = Long.MIN_VALUE;

    private void tick(final long sinceLast, final long busy) {
        this.now += sinceLast;
        final TickTime time = new TickTime(this.previous, this.now, this.now, 0L, this.now + busy, 0L, 0L, 0L, false);
        this.previous = this.now;
        this.exact.addDataFrom(time);
        this.window.add(time.tickStart(), time.differenceFromLastTick(INTERVAL), time.tickLength());
    }

    private static void same(final TickData.SegmentData expected, final TickData.SegmentData actual, final double tolerance) {
        assertEquals(expected.average(), actual.average(), expected.average() * tolerance);
        assertEquals(expected.median(), actual.median(), expected.median() * tolerance);
        assertEquals(expected.least(), actual.least(), expected.least() * tolerance);
        assertEquals(expected.greatest(), actual.greatest(), expected.greatest() * tolerance);
    }

    @Test
    void nothingYet() {
        assertNull(this.window.report(0L));
    }

    @Test
    void singleTick() {
        this.tick(INTERVAL, 7_000_000L);
        final TickData.TickReportData report = this.window.report(this.now);
        assertEquals(1, report.collectedTicks());
        same(this.exact.generateTickReport(null, this.now, INTERVAL).timePerTickData().segmentAll(), report.timePerTickData().segmentAll(), 1.0E-9);
        same(this.exact.generateTickReport(null, this.now, INTERVAL).tpsData().segmentAll(), report.tpsData().segmentAll(), 1.0E-9);
    }

    /** 每個 tick 都一樣時，每一段都和逐 tick 的相同。 */
    @Test
    void steadyTicks() {
        for (int i = 0; i < 3_000; ++i) {
            this.tick(INTERVAL, 10_000_000L);
        }
        final TickData.TickReportData expected = this.exact.generateTickReport(null, this.now, INTERVAL);
        final TickData.TickReportData actual = this.window.report(this.now);
        assertEquals(expected.collectedTicks(), actual.collectedTicks());
        assertEquals(expected.totalTimeTicking(), actual.totalTimeTicking());
        assertEquals(expected.utilisation(), actual.utilisation(), 1.0E-3);
        same(expected.tpsData().segmentAll(), actual.tpsData().segmentAll(), 1.0E-9);
        same(expected.tpsData().segment1PercentWorst(), actual.tpsData().segment1PercentWorst(), 1.0E-9);
        same(expected.timePerTickData().segment95PercentBest(), actual.timePerTickData().segment95PercentBest(), 1.0E-9);
        same(expected.timePerTickData().segment5PercentWorst(), actual.timePerTickData().segment5PercentWorst(), 1.0E-9);
    }

    /** 忽快忽慢時，tick 數、平均、最小與最大仍然是準的，舊的資料會離開。 */
    @Test
    void unevenTicksOverMoreThanTheWindow() {
        final Random random = new Random(7L);
        for (int i = 0; i < 12_000; ++i) {
            this.tick(INTERVAL + random.nextInt(20_000_000), 1_000_000L + random.nextInt(40_000_000));
        }
        final TickData.TickReportData expected = this.exact.generateTickReport(null, this.now, INTERVAL);
        final TickData.TickReportData actual = this.window.report(this.now);
        assertEquals(expected.collectedTicks(), actual.collectedTicks(), expected.collectedTicks() * 0.04); // 邊界最多差一格
        assertEquals(expected.tpsData().segmentAll().average(), actual.tpsData().segmentAll().average(), 0.1);
        assertEquals(expected.timePerTickData().segmentAll().average(), actual.timePerTickData().segmentAll().average(), 300_000.0);
        assertEquals(expected.timePerTickData().segmentAll().greatest(), actual.timePerTickData().segmentAll().greatest(), 100_000.0);
        assertEquals(expected.timePerTickData().segmentAll().least(), actual.timePerTickData().segmentAll().least(), 100_000.0);
        assertEquals(expected.tpsData().rawData().length, actual.tpsData().rawData().length, expected.collectedTicks() * 0.04);
    }
}
