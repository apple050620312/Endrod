package lightcone.metrics;

import ca.spottedleaf.common.time.TickData;
import java.util.Arrays;

/**
 * 固定記憶體的長時間平均 TPS 與耗時。
 *
 * <p>時間切成等長的格子，每格只記 tick 數，以及間隔與耗時的總和、最小值和最大值，不保留逐 tick 資料，
 * 所以不論執行多久、TPS 多高，占用的記憶體都相同。視窗邊界的誤差最多一格。
 *
 * <p>不是執行緒安全的，由呼叫端同步。
 */
public final class TickRateWindow {

    private final long bucketNanos;
    private final long[] epochs;
    private final int[] ticks;
    private final long[] intervals;
    /** tick 本身的耗時，計算使用率用。 */
    private final long[] lengths;
    /** 另外加上 tick 之間的工作，計算每個 tick 的耗時用。 */
    private final long[] busy;
    private final Extremes intervalExtremes;
    private final Extremes busyExtremes;
    /** 第一個 tick 開始的時間，用來判斷有沒有資料已經離開視窗。 */
    private long firstTick = Long.MAX_VALUE;

    private record Extremes(long[] least, long[] greatest) {

        private Extremes(final int buckets) {
            this(new long[buckets], new long[buckets]);
        }

        private void add(final int index, final long value, final boolean first) {
            this.least[index] = first ? value : Math.min(this.least[index], value);
            this.greatest[index] = first ? value : Math.max(this.greatest[index], value);
        }
    }

    public TickRateWindow(final long windowNanos, final int buckets) {
        if (buckets <= 0 || windowNanos < buckets) {
            throw new IllegalArgumentException("window=" + windowNanos + ", buckets=" + buckets);
        }
        this.bucketNanos = windowNanos / buckets;
        this.epochs = new long[buckets];
        this.ticks = new int[buckets];
        this.intervals = new long[buckets];
        this.lengths = new long[buckets];
        this.busy = new long[buckets];
        this.intervalExtremes = new Extremes(buckets);
        this.busyExtremes = new Extremes(buckets);
        Arrays.fill(this.epochs, Long.MIN_VALUE);
    }

    /**
     * @param tickStart tick 開始的時間（{@link System#nanoTime()}）
     * @param sinceLastTick 距離上一個 tick 開始多久
     * @param tickNanos tick 本身的耗時
     * @param betweenNanos 上一個 tick 結束之後、這個 tick 開始之前做的工作
     */
    public void add(final long tickStart, final long sinceLastTick, final long tickNanos, final long betweenNanos) {
        final long busyNanos = tickNanos + betweenNanos;
        this.firstTick = Math.min(this.firstTick, tickStart);
        final long epoch = Math.floorDiv(tickStart, this.bucketNanos);
        final int index = Math.floorMod(epoch, this.epochs.length);
        if (this.epochs[index] != epoch) {
            this.epochs[index] = epoch;
            this.ticks[index] = 0;
            this.intervals[index] = 0L;
            this.lengths[index] = 0L;
            this.busy[index] = 0L;
        }
        this.intervalExtremes.add(index, sinceLastTick, this.ticks[index] == 0);
        this.busyExtremes.add(index, busyNanos, this.ticks[index] == 0);
        ++this.ticks[index];
        this.intervals[index] += sinceLastTick;
        this.lengths[index] += tickNanos;
        this.busy[index] += busyNanos;
    }

    private record Totals(long ticks, long interval, long length, long busy) {}

    private boolean isInside(final int index, final long newest) {
        final long age = newest - this.epochs[index];
        return this.epochs[index] != Long.MIN_VALUE && age >= 0L && age < this.epochs.length;
    }

    private Totals totals(final long now) {
        final long newest = Math.floorDiv(now, this.bucketNanos);
        long totalTicks = 0L;
        long totalInterval = 0L;
        long totalLength = 0L;
        long totalBusy = 0L;
        for (int i = 0; i < this.epochs.length; ++i) {
            if (!this.isInside(i, newest)) {
                continue;
            }
            totalTicks += this.ticks[i];
            totalInterval += this.intervals[i];
            totalLength += this.lengths[i];
            totalBusy += this.busy[i];
        }
        return new Totals(totalTicks, totalInterval, totalLength, totalBusy);
    }

    /** 視窗內的平均 TPS；沒有任何 tick 時回傳 {@code fallback}。 */
    public double averageTps(final long now, final double fallback) {
        final Totals totals = this.totals(now);
        return totals.interval() <= 0L ? fallback : (double)totals.ticks() / ((double)totals.interval() / 1.0E9);
    }

    /** 視窗內每個 tick 平均的耗時（奈秒），包含上一個 tick 結束後做的工作；沒有任何 tick 時是 0。 */
    public double averageBusy(final long now) {
        final Totals totals = this.totals(now);
        return totals.ticks() == 0L ? 0.0 : (double)totals.busy() / totals.ticks();
    }

    /**
     * 視窗內執行 tick 的時間佔全部時間的比例；沒有任何 tick 時是 0。
     *
     * <p>計算方式和 {@link TickData} 相同：tick 之間的工作不算，區域出現的時間比視窗短時仍然除以整個視窗。
     */
    public double busyShare(final long now) {
        return this.busyShare(this.totals(now), now);
    }

    private double busyShare(final Totals totals, final long now) {
        final long start = (Math.floorDiv(now, this.bucketNanos) - this.epochs.length + 1L) * this.bucketNanos;
        // 有資料離開視窗之後，最新的一格還沒過完，實際涵蓋的時間比視窗短
        final long covered = this.firstTick < start ? Math.max(1L, now - start) : this.epochs.length * this.bucketNanos;
        return (double)totals.length() / covered;
    }

    /**
     * 給直接呼叫 {@code getTickReport5m}、{@code getTickReport15m} 的外掛，格式和 {@link TickData#generateTickReport} 相同。
     *
     * <p>tick 數、平均值、最小值與最大值是準的。中位數與百分位數由每一格的平均算出，短暫的尖峰會被攤平。
     *
     * @return 視窗內沒有任何 tick 時是 {@code null}
     */
    public TickData.TickReportData report(final long now) {
        final Totals totals = this.totals(now);
        if (totals.ticks() == 0L) {
            return null;
        }
        final long newest = Math.floorDiv(now, this.bucketNanos);
        long oldest = newest;
        for (int i = 0; i < this.epochs.length; ++i) {
            oldest = this.isInside(i, newest) ? Math.min(oldest, this.epochs[i]) : oldest;
        }
        final int count = Math.toIntExact(totals.ticks());
        return new TickData.TickReportData(
            count, oldest * this.bucketNanos, now, totals.busy(), this.busyShare(totals, now),
            segments(this.perTick(this.intervals, this.intervalExtremes, count, newest), totals.interval(), true),
            segments(this.perTick(this.busy, this.busyExtremes, count, newest), totals.busy(), false),
            segments(new long[count], 0L, false)
        );
    }

    /** 每個 tick 一個由小到大的數字：同一格的都用那一格的平均，頭尾換成真正的最小值與最大值。 */
    private long[] perTick(final long[] sums, final Extremes extremes, final int count, final long newest) {
        final long[] ret = new long[count];
        long least = Long.MAX_VALUE;
        long greatest = Long.MIN_VALUE;
        int index = 0;
        for (int i = 0; i < this.epochs.length; ++i) {
            if (this.isInside(i, newest)) {
                Arrays.fill(ret, index, index + this.ticks[i], sums[i] / this.ticks[i]);
                index += this.ticks[i];
                least = Math.min(least, extremes.least()[i]);
                greatest = Math.max(greatest, extremes.greatest()[i]);
            }
        }
        Arrays.sort(ret);
        ret[count - 1] = greatest;
        ret[0] = count == 1 ? ret[0] : least;
        return ret;
    }

    /** 切法和 {@link TickData} 相同，包括它把最差的 1% 與 5% 放反的順序。 */
    private static TickData.SegmentedAverage segments(final long[] sorted, final long sum, final boolean inverse) {
        final int count = sorted.length;
        final int best99 = count == 1 ? 1 : (int)(0.99 * count);
        final int best95 = count == 1 ? 1 : (int)(0.95 * count);
        return new TickData.SegmentedAverage(
            segment(sorted, 0, count, sum, inverse),
            segment(sorted, 0, best99, sum(sorted, 0, best99), inverse),
            segment(sorted, 0, best95, sum(sorted, 0, best95), inverse),
            segment(sorted, (int)(0.99 * count), count, sum(sorted, (int)(0.99 * count), count), inverse),
            segment(sorted, (int)(0.95 * count), count, sum(sorted, (int)(0.95 * count), count), inverse),
            sorted
        );
    }

    private static long sum(final long[] values, final int from, final int to) {
        long ret = 0L;
        for (int i = from; i < to; ++i) {
            ret += values[i];
        }
        return ret;
    }

    private static TickData.SegmentData segment(final long[] sorted, final int from, final int to, final long sum, final boolean inverse) {
        final int count = to - from;
        final int middle = from + (count >>> 1);
        final double median = (count & 1) == 0 ? (sorted[middle - 1] + sorted[middle]) / 2.0 : sorted[middle];
        return inverse
            ? new TickData.SegmentData(count, count / (sum / 1.0E9), 1.0E9 / median, 1.0E9 / sorted[to - 1], 1.0E9 / sorted[from])
            : new TickData.SegmentData(count, (double)sum / count, median, sorted[from], sorted[to - 1]);
    }
}
