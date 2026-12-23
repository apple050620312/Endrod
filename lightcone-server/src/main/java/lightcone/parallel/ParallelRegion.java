package lightcone.parallel;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一個區域在工作池中的身分。同一區域同一時間只能由一條執行緒提交工作。
 *
 * <p>計算期間，呼叫者與工作者都能用 {@link #current()} 查到自己代表哪個區域。執行緒所有權檢查應該
 * 放行對該區域的讀取，並在 {@link #isReadOnlyPhase()} 為真時擋下所有寫入，包括區域執行緒自己的。
 */
public final class ParallelRegion {

    static final class Phase {
        ParallelRegion region;
    }

    private static final ThreadLocal<Phase> PHASE = ThreadLocal.withInitial(Phase::new);

    final AtomicInteger helpers = new AtomicInteger();
    final ParallelStats stats = new ParallelStats();
    private final Object owner;

    public ParallelRegion(Object owner) {
        this.owner = owner;
    }

    public Object owner() {
        return owner;
    }

    public ParallelStats.Snapshot stats() {
        return stats.snapshot();
    }

    /** 目前執行緒正在替哪個區域計算；不在計算期間則為 {@code null}。 */
    public static ParallelRegion current() {
        return PHASE.get().region;
    }

    public static boolean isReadOnlyPhase() {
        return current() != null;
    }

    static Phase phase() {
        return PHASE.get();
    }

    boolean tryAddHelper(int limit) {
        int current = helpers.get();
        while (current < limit) {
            int witness = helpers.compareAndExchange(current, current + 1);
            if (witness == current) {
                return true;
            }
            current = witness;
        }
        return false;
    }

    @Override
    public String toString() {
        return "ParallelRegion[" + owner + "]";
    }
}
