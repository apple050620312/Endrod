package io.github.apple050620312.lightcone.benchmark.loadgen;

/** 契約的時間軸：啟動時用系統時鐘對齊一次 t0，之後只用單調時鐘往前推。 */
final class Clock {
    private static final long NANOS_PER_MS = 1_000_000;

    private final long originNanos = System.nanoTime();
    private final long originT;

    Clock(long t0UnixMs) {
        originT = System.currentTimeMillis() - t0UnixMs;
    }

    long t() {
        return tAt(System.nanoTime());
    }

    long tAt(long nanos) {
        return Math.max(0, originT + Math.floorDiv(nanos - originNanos, NANOS_PER_MS));
    }

    long nanosAt(long t) {
        return originNanos + (t - originT) * NANOS_PER_MS;
    }
}
