package lightcone.world;

import com.mojang.logging.LogUtils;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.slf4j.Logger;

/** 一個世界能不能卸載、是否已經卸載。每個 {@code ServerLevel} 一份。 */
public final class WorldState {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final AtomicInteger arriving = new AtomicInteger();
    private final Set<Waiting> waiting = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private volatile boolean gone;
    private CompletableFuture<?> encoding = CompletableFuture.completedFuture(null);

    /** 用物件本身識別，同一個工作可以登記好幾次。 */
    private final AtomicBoolean unloading = new AtomicBoolean();

    private static final class Waiting {
        private final Runnable work;

        private Waiting(final Runnable work) {
            this.work = work;
        }
    }

    /** 已經卸載：不再排程它的區域，也不可以再讓玩家前往。設定後不會改回來。 */
    public boolean isClosed() {
        return this.closed;
    }

    void close() {
        this.closed = true;
    }

    /** 登記一份已經送到所在區域、還沒排入寫入的共用資料。{@code next} 一定要會完成，失敗與世界卸載時也是。 */
    synchronized void encode(final CompletableFuture<?> next) {
        this.encoding = CompletableFuture.allOf(this.encoding, next);
    }

    /** 到目前為止登記的共用資料都排入寫入時完成。關閉伺服器之後沒有區域在執行，可能不會完成。 */
    synchronized CompletableFuture<?> encoding() {
        return this.encoding;
    }

    /** 已經從世界清單移除。 */
    void gone() {
        this.gone = true;
        for (final Waiting next : this.waiting) {
            this.abandon(next);
        }
    }

    private void abandon(final Waiting next) {
        if (this.waiting.remove(next)) {
            try {
                next.work.run();
            } catch (final RuntimeException ex) {
                LOGGER.error("Failed to abandon work in an unloaded world", ex);
            }
        }
    }

    /**
     * 等待這個世界載入區塊或執行工作的流程，在世界卸載之後不會收到結果，要在這裡登記怎麼放棄。
     *
     * @param abandon 世界從清單移除之後執行；已經移除時立刻執行
     * @return 收到結果時呼叫一次。回傳 false 代表已經放棄，不可以再繼續
     */
    public BooleanSupplier unlessUnloaded(final Runnable abandon) {
        final Waiting next = new Waiting(abandon);
        this.waiting.add(next);
        if (this.gone) {
            this.abandon(next);
        }
        return () -> this.waiting.remove(next);
    }

    /**
     * 有玩家正要前往這個世界，但還沒出現在玩家清單，期間不可以卸載。
     *
     * @return 抵達或放棄時執行，重複執行沒有作用
     */
    public Runnable arriving() {
        final AtomicBoolean done = new AtomicBoolean();
        this.arriving.incrementAndGet();
        return () -> {
            if (!done.getAndSet(true)) {
                this.arriving.decrementAndGet();
            }
        };
    }

    /** 和 {@link #arriving()} 相同，{@code then} 執行完就視為抵達。 */
    public <T> Consumer<T> arriving(final Consumer<T> then) {
        final Runnable arrived = this.arriving();
        return value -> {
            try {
                then.accept(value);
            } finally {
                arrived.run();
            }
        };
    }

    /** @return 已經有人要求卸載、還沒有結果時是 {@code false} */
    boolean startUnloading() {
        return this.unloading.compareAndSet(false, true);
    }

    void endUnloading() {
        this.unloading.set(false);
    }

    boolean hasArriving() {
        return this.arriving.get() != 0;
    }
}
