package lightcone.metrics;

/**
 * 最近一分鐘每秒實際得到的 tick 數，每位玩家各有一個。
 *
 * <p>區域的平均 TPS 會被大量沒有玩家的區域稀釋，而且區域合併、分割後就會重新計算。
 * 這裡改成跟著玩家計數，換到哪個區域都連續，得到的就是玩家感受到的 TPS。
 *
 * <p>只有擁有這位玩家的執行緒會寫入，任何執行緒都可以讀取。
 */
public final class TickMeter {

    /** 最長可以查詢的秒數。 */
    public static final int MAX_SECONDS = 60;
    private static final int SLOTS = MAX_SECONDS + 2;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final int COUNT_BITS = 16;
    private static final long COUNT_MASK = (1L << COUNT_BITS) - 1L;

    private static final java.lang.invoke.VarHandle SLOT =
        java.lang.invoke.MethodHandles.arrayElementVarHandle(long[].class);

    // 每格把「第幾秒」和「tick 數」放在同一個 long，讀取端不會看到兩者對不上的組合
    private final long[] slots = new long[SLOTS];
    private final long createdNanos;
    private volatile long lastTickNanos;
    private volatile long busyNanos;

    public TickMeter(final long now) {
        this.createdNanos = now;
        this.lastTickNanos = now;
    }

    /**
     * 每個 tick 呼叫一次。
     *
     * @param busyNanos 所在區域上一個 tick 的耗時；區域剛建立還不知道時是 0
     */
    public void tick(final long now, final long busyNanos) {
        if (busyNanos > 0L) {
            this.busyNanos = busyNanos;
        }
        this.tick(now);
    }

    /** 每個 tick 呼叫一次。 */
    public void tick(final long now) {
        // 從 1 開始，避免和初始值 0 混淆
        final long second = Math.max(0L, now - this.createdNanos) / NANOS_PER_SECOND + 1L;
        final int index = (int)(second % SLOTS);
        final long current = (long)SLOT.getOpaque(this.slots, index);
        final long count = (current >>> COUNT_BITS) == second ? Math.min((current & COUNT_MASK) + 1L, COUNT_MASK) : 1L;
        SLOT.setOpaque(this.slots, index, (second << COUNT_BITS) | count);
        this.lastTickNanos = now;
    }

    /**
     * 最近幾秒內完整經過的時間裡，平均每秒得到幾個 tick。
     *
     * @return 建立還不到一秒時回傳 {@code -1}
     */
    public double ticksPerSecond(final long now, final int seconds) {
        if (seconds < 1 || seconds > MAX_SECONDS) {
            throw new IllegalArgumentException("seconds=" + seconds);
        }
        // 還沒過完的這一秒不算，否則結果會偏低
        final long completed = Math.max(0L, now - this.createdNanos) / NANOS_PER_SECOND;
        final long span = Math.min(completed, seconds);
        if (span == 0L) {
            return -1.0;
        }
        long total = 0L;
        for (long second = completed - span + 1L; second <= completed; ++second) {
            final long slot = (long)SLOT.getOpaque(this.slots, (int)(second % SLOTS));
            if ((slot >>> COUNT_BITS) == second) {
                total += slot & COUNT_MASK;
            }
        }
        return (double)total / (double)span;
    }

    /** 所在區域最近一個 tick 的耗時；還不知道時是 0。 */
    public long busyNanos() {
        return this.busyNanos;
    }

    /** 距離上一個 tick 多久。區域卡住時，這個值會比平均值更早反映出來。 */
    public long nanosSinceLastTick(final long now) {
        return Math.max(0L, now - this.lastTickNanos);
    }
}
