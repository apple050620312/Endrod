package endrod.metrics;

import java.util.List;

/**
 * 全伺服器的 TPS，以所有玩家實際得到的 tick 數平均。
 *
 * <p>沒有玩家時改用全域區域的 TPS。全域區域自己卡住時，會依經過的秒數補上這段期間的取樣，
 * 不會因為少取樣而看起來比較好。
 */
public final class ServerTps {

    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final double IDEAL = 20.0;

    private final TickMeter global;
    private final float[] samples = new float[15 * 60];
    private long sampled;
    private long lastSample;

    public ServerTps(final long now) {
        this.global = new TickMeter(now);
        this.lastSample = now;
    }

    /** 全域區域每個 tick 呼叫一次。 */
    public synchronized void tick(final long now, final List<TickMeter> players) {
        this.global.tick(now);
        final long elapsed = (now - this.lastSample) / NANOS_PER_SECOND;
        if (elapsed <= 0L) {
            return;
        }
        this.lastSample += elapsed * NANOS_PER_SECOND;
        final float sample = (float)this.sample(now, (int)Math.min(elapsed, TickMeter.MAX_SECONDS), players);
        for (long i = Math.min(elapsed, this.samples.length); i > 0L; --i) {
            this.samples[(int)(this.sampled++ % this.samples.length)] = sample;
        }
    }

    private double sample(final long now, final int seconds, final List<TickMeter> players) {
        double total = 0.0;
        int count = 0;
        for (final TickMeter player : players) {
            final double tps = player.ticksPerSecond(now, seconds);
            if (tps >= 0.0) {
                total += tps;
                ++count;
            }
        }
        return count == 0 ? this.global.ticksPerSecond(now, seconds) : total / count;
    }

    /** 最近幾秒的平均；剛啟動還沒有取樣時回傳 20。 */
    public synchronized double average(final int seconds) {
        final int count = (int)Math.min(Math.min(seconds, this.samples.length), this.sampled);
        if (count <= 0) {
            return IDEAL;
        }
        double total = 0.0;
        for (long i = this.sampled - count; i < this.sampled; ++i) {
            total += this.samples[(int)(i % this.samples.length)];
        }
        return total / count;
    }
}
