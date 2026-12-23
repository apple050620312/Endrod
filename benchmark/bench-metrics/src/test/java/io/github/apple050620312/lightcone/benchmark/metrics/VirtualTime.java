package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.function.LongSupplier;

/** 由測試推進的單調時鐘，從負數開始以確認沒有假設 nanoTime 是正的。 */
final class VirtualTime implements LongSupplier {

    static final long ORIGIN = -7_000_000_000_123L;

    private volatile long nanos = ORIGIN;

    @Override
    public long getAsLong() {
        return this.nanos;
    }

    void setMillis(final long millis) {
        this.setNanos(ORIGIN + millis * 1_000_000L);
    }

    void setNanos(final long value) {
        if (value < this.nanos) {
            throw new IllegalArgumentException("時間倒退");
        }
        this.nanos = value;
    }

    RunClock clock() {
        return new RunClock(this, ORIGIN);
    }
}
