package lightcone.schedule;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全域 tick 停住所有區域之後，先讓區域各走完一個 tick，才開始下一個全域 tick。
 *
 * <p>外掛的同步工作每個 tick 都做很久時，全域 tick 一結束就又到期。區域在兩次獨占之間只來得及走到下一個安全點，
 * 會一直走不完一個 tick。Paper 的主執行緒做完外掛的工作，世界也會走一格，所以沒有這個問題。
 *
 * <p>停住時做到一半的 tick 不算，要等之後才開始的那一個：只等前者收尾的話，下一個 tick 還沒開始就又被停住，
 * 玩家會連續等兩次。
 *
 * <p>{@link #stopped} 與 {@link #mustYield} 只由執行全域 tick 的執行緒呼叫，前後兩次由排程器保證先後。
 */
public final class GlobalTurns {

    /** 最多讓出這麼久，免得一個卡住的區域擋住全域 tick。 */
    static final long MAX_YIELD_NANOS = 1_000_000_000L;
    /** 還沒輪到時，隔多久再看一次。 */
    public static final long RETRY_NANOS = 1_000_000L;

    /** 一個排程中的區域。 */
    public final class Turn {
        private final long since;
        /** 最近做完的那個 tick 是什麼時候開始的。 */
        private volatile long lastStart;

        private Turn(final long now) {
            this.since = now;
            this.lastStart = now;
        }

        /** 區域做完一個 tick。 */
        public void finished(final long startedAt) {
            this.lastStart = startedAt;
        }

        /** 區域不再排程，不必等它。 */
        public void remove() {
            GlobalTurns.this.regions.remove(this);
        }
    }

    private final Set<Turn> regions = ConcurrentHashMap.newKeySet();
    private long stoppedNanos;
    private long releasedAt;

    /** 區域開始排程。合併與分割產生的區域也算新的。 */
    public Turn add(final long now) {
        final Turn turn = new Turn(now);
        this.regions.add(turn);
        return turn;
    }

    /**
     * 一個全域 tick 結束。
     *
     * @param nanos 期間停住所有區域多久，沒有停住時是 0
     * @param releasedAt 最後一次讓區域繼續執行的時刻
     */
    public void stopped(final long nanos, final long releasedAt) {
        this.stoppedNanos = nanos;
        this.releasedAt = releasedAt;
    }

    /** @return 下一個全域 tick 是不是還要先讓區域執行。讓出的時間不會比停住的久 */
    public boolean mustYield(final long now) {
        if (this.stoppedNanos <= 0L) {
            return false;
        }
        if (now - this.releasedAt < Math.min(this.stoppedNanos, MAX_YIELD_NANOS)) {
            for (final Turn turn : this.regions) {
                if (turn.since - this.releasedAt < 0L && turn.lastStart - this.releasedAt < 0L) {
                    return true;
                }
            }
        }
        this.stoppedNanos = 0L;
        return false;
    }
}
