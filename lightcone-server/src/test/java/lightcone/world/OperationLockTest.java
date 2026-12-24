package lightcone.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class OperationLockTest {

    private final OperationLock lock = new OperationLock();
    private final List<String> steps = new ArrayList<>();

    @Test
    void nothingStartsAfterShutdown() {
        assertTrue(this.lock.stop(1L, TimeUnit.SECONDS));
        assertFalse(this.lock.begin(false));
        assertFalse(this.lock.commit(false, () -> this.steps.add("外掛")));
        assertEquals(List.of(), this.steps);
    }

    @Test
    void shutdownThreadMayStillStart() {
        this.lock.stop(1L, TimeUnit.SECONDS);
        assertTrue(this.lock.begin(true));
        assertTrue(this.lock.begin(true), "事件處理函式可以再建立或卸載");
        assertTrue(this.lock.commit(true, () -> this.steps.add("關閉伺服器")));
        this.lock.end();
        this.lock.end();
        assertEquals(List.of("關閉伺服器"), this.steps);
    }

    @Test
    void shutdownWaitsForTheRunningOne() throws Exception {
        assertTrue(this.lock.begin(false));
        final CompletableFuture<Boolean> stop = CompletableFuture.supplyAsync(() -> this.lock.stop(15L, TimeUnit.SECONDS));
        Thread.sleep(100L);
        assertFalse(stop.isDone());
        assertTrue(this.lock.commit(false, () -> this.steps.add("關閉")), "還在等它，所以可以做完");
        this.lock.end();
        assertTrue(stop.get());
        assertFalse(this.lock.begin(false));
    }

    @Test
    void timeoutBeforeCommit() throws Exception {
        assertTrue(this.lock.begin(false));
        assertFalse(CompletableFuture.supplyAsync(() -> this.lock.stop(50L, TimeUnit.MILLISECONDS)).get());
        assertFalse(this.lock.commit(false, () -> this.steps.add("關閉")), "關閉伺服器時已經開始存這個世界");
        assertFalse(this.lock.begin(false), "事件處理函式也不可以再開始");
        assertFalse(CompletableFuture.supplyAsync(() -> this.lock.begin(true)).get(), "關閉伺服器的執行緒不可以一直等");
        this.lock.end();
        assertTrue(CompletableFuture.supplyAsync(() -> this.lock.begin(true)).get());
        assertEquals(List.of(), this.steps);
    }

    @Test
    void waitingForTheLockWhenShutdownStarts() throws Exception {
        assertTrue(this.lock.begin(false));
        final CountDownLatch started = new CountDownLatch(1);
        final CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(() -> {
            started.countDown();
            return this.lock.begin(false);
        });
        started.await();
        Thread.sleep(100L);
        assertFalse(CompletableFuture.supplyAsync(() -> this.lock.stop(50L, TimeUnit.MILLISECONDS)).get());
        this.lock.end();
        assertFalse(waiting.get());
        assertTrue(this.lock.begin(true), "被拒絕的一方要歸還鎖");
    }

    @Test
    void interruptedShutdownStillStops() {
        Thread.currentThread().interrupt();
        assertTrue(this.lock.stop(1L, TimeUnit.SECONDS));
        assertTrue(Thread.interrupted());
        assertFalse(this.lock.begin(false));
    }

    @Test
    void oneFailedArrivalDoesNotStopTheOthers() {
        final List<String> lost = new ArrayList<>();
        WorldOperations.placeEach(List.of("a", "壞", "忙", "b"), next -> {
            this.steps.add(next);
            if (next.equals("壞") || next.equals("忙") && !this.steps.contains("b")) {
                throw new IllegalStateException(next);
            }
        }, lost::add);
        assertEquals(List.of("a", "壞", "忙", "b", "壞", "忙"), this.steps, "失敗的在其他都放好之後再試一次");
        assertEquals(List.of("壞"), lost);
    }
}
