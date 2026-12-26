package lightcone.plugin;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.jspecify.annotations.Nullable;

/**
 * 停住所有區域時，不讓大家陪著一個忙碌的區域等。
 *
 * <p>要求停住之後，每個區域做完手上的一件事就不再往前走，直到最後一個也停下來。有一件事要做 2 秒的話，全部都得陪著停 2 秒。
 * 所以每次只要求一下子，還有人沒停就放掉大家，等那個區域做完再試。試得越久，每次要求的時間越長，區域一直很忙時也停得住。
 *
 * <p>一個要求用一個，不可以重複使用。
 */
final class StopAttempts implements PluginGate.Patience<Object> {

    /** 第一次要求多久；平常的一件事不到 1 毫秒，都來得及停住。 */
    static final long FIRST_NANOS = TimeUnit.MILLISECONDS.toNanos(10L);
    /** 之後每次加倍，到一個 tick 的長度為止。 */
    static final long LONGEST_NANOS = TimeUnit.MILLISECONDS.toNanos(50L);
    /** 已經等了很久時，每次要求的時間至少是等待時間的幾分之一。 */
    private static final int SHARE = 20;
    /** 放掉大家之後，最多過幾倍的時間再試。 */
    private static final int REST = 10;
    private static final long LONGEST_REST_NANOS = TimeUnit.MILLISECONDS.toNanos(500L);
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(1L);
    /** 不可以放棄的要求過了這麼久還沒成功，就直接停住大家，一直等下去。 */
    static final long LIMIT_NANOS = TimeUnit.SECONDS.toNanos(10L);

    private final @Nullable StopPatience patience;
    /** 每次呼叫只試一下，不等忙碌的區域。 */
    private final boolean brief;
    private long start;
    private long hold;
    /** 上一次試完的時間。 */
    private long last;
    private List<PluginGate.Running<Object>> blockers = List.of();
    private boolean over;

    /** @param patience 什麼時候放棄；不可以放棄時是 {@code null} */
    StopAttempts(final @Nullable StopPatience patience) {
        this(patience, false);
    }

    private StopAttempts(final @Nullable StopPatience patience, final boolean brief) {
        this.patience = patience;
        this.brief = brief;
    }

    /**
     * 只試一下，停不住就讓 {@link #reserve} 回傳 {@code false}，呼叫的執行緒可以繼續做自己的事。過一會再用同一個試，
     * 要求的時間才會越來越長，一直很忙時也停得住。
     */
    static StopAttempts brief() {
        return new StopAttempts(null, true);
    }

    /**
     * 先取得獨占並保留到工作單位結束，見 {@link PluginGate#reserve}。只能在沒有做到一半的操作時呼叫。
     *
     * @param atOnce 已經持有權利，或持有區塊系統的鎖：不可以放掉大家再試
     * @return 放棄時是 {@code false}；{@code true} 不代表已經取得，仍要接著呼叫 {@link PluginGate#enterExclusive}
     */
    boolean reserve(final PluginGate<Object> gate, final String plugin, final boolean atOnce) {
        if (this.brief) {
            return atOnce || gate.isClosed() || this.tryOnce(gate, plugin);
        }
        this.start = System.nanoTime();
        while (!atOnce && !gate.isClosed()) {
            final long waited = System.nanoTime() - this.start;
            if (this.patience == null && waited >= LIMIT_NANOS) {
                return true;
            }
            this.lengthen(waited);
            if (gate.reserve(plugin, this)) {
                return true;
            }
            if (this.over) {
                return false;
            }
            this.rest(gate);
        }
        return this.patience == null || gate.reserve(plugin, this.patience);
    }

    private boolean tryOnce(final PluginGate<Object> gate, final String plugin) {
        final long now = System.nanoTime();
        if (this.hold == 0L) {
            this.start = now;
        } else if (now - this.last < this.longestRest() && this.isBlocked(gate)) {
            return false;
        }
        this.lengthen(now - this.start);
        final boolean reserved = gate.reserve(plugin, this);
        this.last = System.nanoTime();
        return reserved;
    }

    private void lengthen(final long waited) {
        this.hold = Math.max(this.hold == 0L ? FIRST_NANOS : Math.min(this.hold * 2L, LONGEST_NANOS), waited / SHARE);
    }

    private long longestRest() {
        return Math.min(this.hold * REST, LONGEST_REST_NANOS);
    }

    /** 剛才沒停下來的區域是不是還在做同一件事。 */
    private boolean isBlocked(final PluginGate<Object> gate) {
        return this.blockers.isEmpty() || gate.anyRunning(this.blockers);
    }

    @Override
    public boolean isOver(final long waitedNanos, final List<PluginGate.Running<Object>> running) {
        if (waitedNanos < this.hold) {
            return false;
        }
        this.blockers = running;
        this.over = this.patience != null && this.patience.isOver(System.nanoTime() - this.start, running);
        return true;
    }

    /** 等到剛才沒停下來的區域都做完這個 tick。太久的話先再試一次，它可能只是還有很多小事。 */
    private void rest(final PluginGate<Object> gate) {
        final long from = System.nanoTime();
        final long limit = this.longestRest();
        boolean interrupted = false;
        do {
            LockSupport.parkNanos(POLL_NANOS);
            interrupted |= Thread.interrupted();
            gate.safepoint(); // 這時沒有做到一半的操作，別人要停住所有區域的話，這裡也要停
        } while (System.nanoTime() - from < limit && this.isBlocked(gate));
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** {@link #reserve} 回傳 {@code false} 時要丟出的例外。 */
    RuntimeException failure(final String caller) {
        return this.brief ? new CrossRegionConflictException(caller, "有區域正在忙，要過一會再試") : this.patience.failure(caller);
    }
}
