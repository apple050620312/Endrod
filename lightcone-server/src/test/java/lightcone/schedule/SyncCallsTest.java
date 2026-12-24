package lightcone.schedule;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.jsonrpc.methods.InvalidParameterJsonRpcException;
import net.minecraft.server.jsonrpc.methods.InvalidRequestJsonRpcException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 關閉伺服器之後不能再恢復，所以整個流程放在同一個測試裡。 */
@Timeout(30)
class SyncCallsTest {

    @BeforeAll
    static void 準備() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static CompletableFuture<Boolean> call(final Runnable work) throws InterruptedException {
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        final Thread thread = new Thread(() -> result.complete(SyncCalls.call(work)));
        thread.start();
        while (thread.getState() != Thread.State.WAITING && !result.isDone()) {
            Thread.sleep(1L);
        }
        return result;
    }

    /** 伺服器管理協定的執行緒：送出後等待結果。 */
    private static <V> CompletableFuture<V> manage(final Supplier<V> work) throws InterruptedException {
        final CompletableFuture<V> result = new CompletableFuture<>();
        final Thread thread = new Thread(() -> ManagementCalls.submit(work).whenComplete((value, failure) -> {
            if (failure == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(failure);
            }
        }));
        thread.start();
        while (thread.getState() != Thread.State.WAITING && !result.isDone()) {
            Thread.sleep(1L);
        }
        return result;
    }

    private static Throwable failure(final CompletableFuture<?> result) {
        return assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS)).getCause();
    }

    @Test
    void 等待中的事件在關閉伺服器時一定放行() throws Exception {
        // 平常：由 tick 執行，等待者得到結果；丟出例外也要放行
        final AtomicBoolean ran = new AtomicBoolean();
        final CompletableFuture<Boolean> normal = call(() -> ran.set(true));
        final CompletableFuture<Boolean> failing = call(() -> { throw new IllegalStateException("預期的例外"); });
        assertFalse(normal.isDone());
        SyncCalls.tick();
        assertEquals(true, normal.get(5, TimeUnit.SECONDS));
        assertTrue(failing.get(5, TimeUnit.SECONDS));
        assertTrue(ran.get());

        // 管理協定：結果與例外都要交回去，錯誤碼要靠例外的種類決定
        final CompletableFuture<String> value = manage(() -> "結果");
        final CompletableFuture<String> invalid = manage(() -> { throw new InvalidParameterJsonRpcException("參數不對"); });
        assertFalse(value.isDone());
        SyncCalls.tick();
        assertEquals("結果", value.get(5, TimeUnit.SECONDS));
        assertInstanceOf(InvalidParameterJsonRpcException.class, failure(invalid));

        // 關閉伺服器：還沒開始的取消，之後的呼叫立刻結束，而且都不會執行
        final AtomicBoolean late = new AtomicBoolean();
        final CompletableFuture<Boolean> waiting = call(() -> late.set(true));
        final CompletableFuture<Boolean> managed = manage(() -> late.getAndSet(true));
        SyncCalls.close();
        assertInstanceOf(InvalidRequestJsonRpcException.class, failure(managed));
        assertInstanceOf(InvalidRequestJsonRpcException.class, failure(manage(() -> late.getAndSet(true))));
        assertFalse(waiting.get(5, TimeUnit.SECONDS));
        assertFalse(call(() -> late.set(true)).get(5, TimeUnit.SECONDS));
        SyncCalls.tick();
        assertFalse(late.get());
    }
}
