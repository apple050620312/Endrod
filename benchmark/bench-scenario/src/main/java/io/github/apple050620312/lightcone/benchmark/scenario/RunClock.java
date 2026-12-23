package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.function.LongSupplier;

/** 啟動時對齊一次系統時鐘，之後只用單調時鐘換算 {@code t}。 */
public final class RunClock {

    private static final double NANOS_PER_MILLI = 1_000_000.0;

    private final LongSupplier nanoTime;
    private final long originNanos;
    private final long originT;
    private final double speed;

    RunClock(final LongSupplier nanoTime, final long originT, final double speed) {
        this.nanoTime = nanoTime;
        this.originNanos = nanoTime.getAsLong();
        this.originT = originT;
        this.speed = speed;
    }

    public static RunClock system(final long t0UnixMs) {
        return new RunClock(System::nanoTime, System.currentTimeMillis() - t0UnixMs, 1.0);
    }

    public long now() {
        final double elapsed = (this.nanoTime.getAsLong() - this.originNanos) / NANOS_PER_MILLI * this.speed;
        return Math.max(0L, this.originT + (long) Math.floor(elapsed));
    }

    /** 只能在外掛自己的執行緒呼叫，不可以在 tick 執行緒上等待。 */
    public void sleepUntil(final long t) throws InterruptedException {
        for (long left = t - this.now(); left > 0; left = t - this.now()) {
            Thread.sleep(this.millisUntil(t));
        }
    }

    /** 到 {@code t} 為止實際要等的毫秒數；還沒到時至少是 1。 */
    long millisUntil(final long t) {
        final long left = t - this.now();
        return left <= 0L ? 0L : Math.max(1L, (long) (left / this.speed));
    }
}
