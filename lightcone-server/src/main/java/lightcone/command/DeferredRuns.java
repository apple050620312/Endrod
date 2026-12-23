package lightcone.command;

import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 操作做到一半時不能執行的工作。留在觸發它的執行緒上，到這個操作結束後的安全點才依序執行，所以不會有別的操作插在中間。
 */
public final class DeferredRuns {

    private final ThreadLocal<ArrayDeque<Runnable>> own = ThreadLocal.withInitial(ArrayDeque::new);
    /** 所有執行緒合計。安全點非常多，沒有工作時不可以每次都查執行緒的佇列。 */
    private final AtomicInteger waiting = new AtomicInteger();

    public void add(final Runnable run) {
        this.own.get().add(run);
        this.waiting.incrementAndGet();
    }

    /** 這條執行緒是否有工作要做。 */
    public boolean isPending() {
        return this.waiting.get() != 0 && !this.own.get().isEmpty();
    }

    /** @return 這條執行緒的下一個工作；沒有時是 null */
    public Runnable poll() {
        final Runnable run = this.own.get().poll();
        if (run != null) {
            this.waiting.decrementAndGet();
        }
        return run;
    }
}
