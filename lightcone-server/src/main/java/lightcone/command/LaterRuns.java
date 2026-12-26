package lightcone.command;

import com.mojang.logging.LogUtils;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.slf4j.Logger;

/**
 * 由全域區域在獨占下依序補做的工作。關閉伺服器時全域區域不再執行，剩下的要由關閉伺服器的執行緒呼叫 {@link #finish} 做完：
 * 觸發這些工作的進度已經存成完成，漏掉就再也不會執行。
 */
public final class LaterRuns {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final ConcurrentLinkedQueue<Runnable> waiting = new ConcurrentLinkedQueue<>();
    private final Consumer<Runnable> global;
    private final Consumer<Runnable> nextTick;
    private final Predicate<Runnable> exclusive;
    private final BooleanSupplier closing;

    /**
     * @param global 排進全域區域
     * @param nextTick 隔一個 tick 再排進全域區域；同一個 tick 會把佇列取到空，馬上排回去就沒完沒了
     * @param exclusive 在獨占下執行；現在無法取得獨占時不執行並回傳 false
     * @param closing 伺服器正在停止
     */
    public LaterRuns(
        final Consumer<Runnable> global, final Consumer<Runnable> nextTick, final Predicate<Runnable> exclusive, final BooleanSupplier closing
    ) {
        this.global = global;
        this.nextTick = nextTick;
        this.exclusive = exclusive;
        this.closing = closing;
    }

    public void add(final Runnable run) {
        this.waiting.add(run);
        this.global.accept(this::next);
    }

    private void next() {
        // 關閉伺服器期間不再重排：全域區域會一直重試同一個工作而無法結束
        if (!this.exclusive.test(this::runOne) && !this.closing.getAsBoolean()) {
            this.nextTick.accept(this::next);
        }
    }

    private void runOne() {
        final Runnable run = this.waiting.poll();
        if (run == null) {
            return;
        }
        try {
            run.run();
        } catch (final Exception ex) {
            LOGGER.error("執行延後的函式或指令時發生錯誤", ex);
        }
    }

    /**
     * 所有區域都停止之後，由關閉伺服器的執行緒呼叫。
     *
     * @return 還有幾個沒有執行；有區域停不下來時才不是 0
     */
    public int finish() {
        while (!this.waiting.isEmpty()) {
            if (!this.exclusive.test(this::runOne)) {
                return this.waiting.size();
            }
        }
        return 0;
    }
}
