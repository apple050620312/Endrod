package io.github.apple050620312.lightcone.benchmark.metrics;

import java.time.Instant;
import java.util.function.LongSupplier;

/** 啟動時對齊一次系統時鐘，之後只用單調時鐘換算 {@code t}。 */
public final class RunClock {

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private final LongSupplier nanoTime;
    private final long t0Nanos;

    /** @param t0Nanos {@code t = 0} 對應的單調時鐘值，可以是負的 */
    RunClock(final LongSupplier nanoTime, final long t0Nanos) {
        this.nanoTime = nanoTime;
        this.t0Nanos = t0Nanos;
    }

    public static RunClock system(final long t0UnixMs) {
        long bestGap = Long.MAX_VALUE;
        long t0Nanos = 0L;
        // 兩次 nanoTime 之間讀系統時鐘，取間隔最短的一次，避免剛好被排程打斷
        for (int i = 0; i < 16; ++i) {
            final long before = System.nanoTime();
            final Instant now = Instant.now();
            final long after = System.nanoTime();
            if (after - before < bestGap) {
                bestGap = after - before;
                final long sinceT0 = (now.getEpochSecond() * 1000L - t0UnixMs) * NANOS_PER_MILLI + now.getNano();
                t0Nanos = before + (after - before) / 2L - sinceT0;
            }
        }
        return new RunClock(System::nanoTime, t0Nanos);
    }

    public long nanos() {
        return this.nanoTime.getAsLong();
    }

    public long toT(final long nanos) {
        return Math.max(0L, Math.floorDiv(nanos - this.t0Nanos, NANOS_PER_MILLI));
    }

    public long toNanos(final long t) {
        return this.t0Nanos + t * NANOS_PER_MILLI;
    }
}
