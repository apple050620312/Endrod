package lightcone.metrics;

import java.util.Arrays;

/**
 * 固定記憶體的長時間平均 TPS。
 *
 * <p>時間切成等長的格子，每格只記 tick 數與相鄰 tick 的間隔總和，不保留逐 tick 資料，
 * 所以不論執行多久、TPS 多高，占用的記憶體都相同。視窗邊界的誤差最多一格。
 *
 * <p>不是執行緒安全的，由呼叫端同步。
 */
public final class TickRateWindow {

    private final long bucketNanos;
    private final long[] epochs;
    private final int[] ticks;
    private final long[] intervals;

    public TickRateWindow(final long windowNanos, final int buckets) {
        if (buckets <= 0 || windowNanos < buckets) {
            throw new IllegalArgumentException("window=" + windowNanos + ", buckets=" + buckets);
        }
        this.bucketNanos = windowNanos / buckets;
        this.epochs = new long[buckets];
        this.ticks = new int[buckets];
        this.intervals = new long[buckets];
        Arrays.fill(this.epochs, Long.MIN_VALUE);
    }

    /**
     * @param tickStart tick 開始的時間（{@link System#nanoTime()}）
     * @param sinceLastTick 距離上一個 tick 開始多久
     */
    public void add(final long tickStart, final long sinceLastTick) {
        final long epoch = Math.floorDiv(tickStart, this.bucketNanos);
        final int index = Math.floorMod(epoch, this.epochs.length);
        if (this.epochs[index] != epoch) {
            this.epochs[index] = epoch;
            this.ticks[index] = 0;
            this.intervals[index] = 0L;
        }
        ++this.ticks[index];
        this.intervals[index] += sinceLastTick;
    }

    /** 視窗內的平均 TPS；沒有任何 tick 時回傳 {@code fallback}。 */
    public double averageTps(final long now, final double fallback) {
        final long newest = Math.floorDiv(now, this.bucketNanos);
        long totalTicks = 0L;
        long totalInterval = 0L;
        for (int i = 0; i < this.epochs.length; ++i) {
            final long age = newest - this.epochs[i];
            if (this.epochs[i] == Long.MIN_VALUE || age < 0L || age >= this.epochs.length) {
                continue;
            }
            totalTicks += this.ticks[i];
            totalInterval += this.intervals[i];
        }
        return totalInterval <= 0L ? fallback : (double)totalTicks / ((double)totalInterval / 1.0E9);
    }
}
