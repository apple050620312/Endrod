package lightcone.schedule;

import io.papermc.paper.threadedregions.TickRegions;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * 沒做成、要隔一個 tick 再試的工作。
 *
 * <p>全域區域的佇列在同一個 tick 裡會一直取到空；{@code regions.tasks-between-ticks} 開啟時，各區域的佇列在兩個
 * tick 之間也會執行。這時直接排回去等於一直空轉，重試次數也馬上用完。
 */
public final class NextTick {

    private static final Executor LATER = CompletableFuture.delayedExecutor(50L, TimeUnit.MILLISECONDS, Runnable::run);

    private NextTick() {}

    /** @param enqueue 把工作排進全域區域；在別的執行緒上呼叫 */
    public static void global(final Runnable enqueue) {
        LATER.execute(enqueue);
    }

    /** @param enqueue 把工作排進某個區域；可能在別的執行緒上呼叫 */
    public static void region(final Runnable enqueue) {
        if (TickRegions.getScheduler().lightcone$runsBetweenTicks()) {
            LATER.execute(enqueue);
        } else {
            enqueue.run(); // 這個 tick 不會再輪到
        }
    }
}
