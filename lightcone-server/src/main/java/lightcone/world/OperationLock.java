package lightcone.world;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 讓世界的建立、卸載和關閉伺服器時的存檔互斥。兩條執行緒同時存同一個世界時，先完成的一方會停掉寫入，另一方就永遠等不到。
 *
 * <p>關閉伺服器並開始存檔之後，只有關閉伺服器的執行緒可以再開始（外掛的 {@code onDisable}）。等不到進行中的那一次時，由 {@link #commit}
 * 決定那個世界歸誰存：已經關閉的由卸載的一方存完，還沒關閉的在關閉伺服器時存檔。
 */
final class OperationLock {

    /** 關閉伺服器的執行緒搶鎖的上限：被拒絕的執行緒只會持有一瞬間，超過就是那一次還沒做完。 */
    private static final long SHUTDOWN_BEGIN_SECONDS = 1L;

    private final ReentrantLock running = new ReentrantLock();
    private volatile boolean stopping;

    /**
     * 可以重入。
     *
     * @return 不可以開始時回傳 false，這時不需要 {@link #end}
     */
    boolean begin(final boolean shutdownThread) {
        if (this.stopping) {
            return shutdownThread && this.tryLock(SHUTDOWN_BEGIN_SECONDS, TimeUnit.SECONDS);
        }
        this.running.lock();
        if (this.stopping && !shutdownThread) {
            this.running.unlock(); // 等鎖的期間開始關閉伺服器
            return false;
        }
        return true;
    }

    void end() {
        this.running.unlock();
    }

    /**
     * 執行之後就不能回頭的那一步。
     *
     * @return 已經開始關閉伺服器時不執行並回傳 false
     */
    synchronized boolean commit(final boolean shutdownThread, final Runnable step) {
        if (this.stopping && !shutdownThread) {
            return false;
        }
        step.run();
        return true;
    }

    /**
     * 等進行中的那一次做完，並且不再讓別的執行緒開始。等不到時也一樣。
     *
     * @return 是否等到了
     */
    boolean stop(final long time, final TimeUnit unit) {
        final boolean done = this.tryLock(time, unit);
        synchronized (this) {
            this.stopping = true;
        }
        if (done) {
            this.running.unlock();
        }
        return done;
    }

    private boolean tryLock(final long time, final TimeUnit unit) {
        try {
            return this.running.tryLock(time, unit);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return this.running.tryLock();
        }
    }
}
