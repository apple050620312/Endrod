package lightcone.schedule;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 停服之後不能再恢復，所以整個流程放在同一個測試裡。 */
@Timeout(30)
class SyncCallsTest {

    private static CompletableFuture<Boolean> call(final Runnable work) throws InterruptedException {
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        final Thread thread = new Thread(() -> result.complete(SyncCalls.call(work)));
        thread.start();
        while (thread.getState() != Thread.State.WAITING && !result.isDone()) {
            Thread.sleep(1L);
        }
        return result;
    }

    @Test
    void 等待中的事件在停服時一定放行() throws Exception {
        // 平常：由 tick 執行，等待者得到結果；丟出例外也要放行
        final AtomicBoolean ran = new AtomicBoolean();
        final CompletableFuture<Boolean> normal = call(() -> ran.set(true));
        final CompletableFuture<Boolean> failing = call(() -> { throw new IllegalStateException("預期的例外"); });
        assertFalse(normal.isDone());
        SyncCalls.tick();
        assertEquals(true, normal.get(5, TimeUnit.SECONDS));
        assertTrue(failing.get(5, TimeUnit.SECONDS));
        assertTrue(ran.get());

        // 停服：還沒開始的取消，之後的呼叫立刻返回，而且都不會執行
        final AtomicBoolean late = new AtomicBoolean();
        final CompletableFuture<Boolean> waiting = call(() -> late.set(true));
        SyncCalls.close();
        assertFalse(waiting.get(5, TimeUnit.SECONDS));
        assertFalse(call(() -> late.set(true)).get(5, TimeUnit.SECONDS));
        SyncCalls.tick();
        assertFalse(late.get());
    }
}
