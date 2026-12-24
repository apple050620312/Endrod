package lightcone.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ChunkFutureTest {

    private final ArrayDeque<Runnable> region = new ArrayDeque<>();
    private boolean owned;
    private final List<String> ran = new ArrayList<>();
    private final ChunkFuture<String> future = new ChunkFuture<>(action -> {
        if (this.owned) {
            action.run();
        } else {
            this.region.add(action);
        }
    });

    private void runRegion() {
        this.owned = true;
        for (Runnable task; (task = this.region.poll()) != null;) {
            task.run();
        }
        this.owned = false;
    }

    private void note(final String what) {
        this.ran.add(what + (this.owned ? "" : "（錯的執行緒）"));
    }

    /** 已經完成才接上的動作，一般的 future 會直接在接上的執行緒執行。 */
    @Test
    void lateActionsRunOnTheOwner() {
        this.future.complete("chunk");
        final CompletableFuture<Void> last = this.future.thenApply(value -> {
            this.note("apply");
            return value + "!";
        }).whenComplete((value, _) -> this.note(value)).thenAccept(this::note);
        assertFalse(last.isDone());
        assertTrue(this.ran.isEmpty());
        this.runRegion();
        assertTrue(last.isDone());
        assertEquals(List.of("apply", "chunk!", "chunk!"), this.ran);
        // 前一個動作做完之後才接的也一樣
        last.thenRun(() -> this.note("run"));
        assertEquals(3, this.ran.size());
        this.runRegion();
        assertEquals("run", this.ran.getLast());
    }

    /** 先接好的動作在完成的當下執行，不多繞一圈。 */
    @Test
    void earlyActionsRunImmediately() {
        this.future.thenAccept(this::note);
        this.owned = true;
        this.future.complete("chunk");
        assertEquals(List.of("chunk"), this.ran);
        assertTrue(this.region.isEmpty());
        assertEquals("next", this.future.handle((_, _) -> "next").join());
    }

    @Test
    void failuresPassThrough() {
        final IllegalStateException failure = new IllegalStateException("測試");
        final CompletableFuture<Void> last = this.future.thenApply(_ -> {
            throw failure;
        }).thenAccept(_ -> this.note("不應該執行"));
        this.owned = true;
        this.future.complete("chunk");
        assertEquals(failure, assertThrows(CompletionException.class, last::join).getCause());
        assertEquals("救回", last.handle((_, thrown) -> thrown.getCause() == failure ? "救回" : "不對").join());
        assertTrue(this.ran.isEmpty());
    }

    /** 先接 exceptionally 再接其他動作也一樣。 */
    @Test
    void actionsAfterExceptionallyRunOnTheOwner() {
        this.future.complete("chunk");
        this.future.exceptionally(_ -> "壞了").thenAccept(this::note);
        final ChunkFuture<String> failed = new ChunkFuture<>(this.region::add);
        failed.completeExceptionally(new IllegalStateException("測試"));
        failed.exceptionally(_ -> "救回").thenAccept(this::note);
        assertTrue(this.ran.isEmpty());
        this.runRegion();
        assertEquals(List.of("chunk", "救回"), this.ran);
    }

    /** 和一般的 future 相同，取消之後還沒開始的動作不執行。 */
    @Test
    void cancelledActionsDoNotRun() {
        final CompletableFuture<Void> action = this.future.thenAccept(this::note);
        assertTrue(action.cancel(false));
        this.owned = true;
        this.future.complete("chunk");
        assertTrue(this.ran.isEmpty());
        assertTrue(action.isCancelled());
    }

    /** 接在另一個非同步動作後面的，跟著那個動作完成的執行緒走。 */
    @Test
    void composedResultFollowsTheInnerStage() {
        final CompletableFuture<String> teleport = new CompletableFuture<>();
        final CompletableFuture<Void> last = this.future.thenCompose(_ -> teleport).thenAccept(value -> this.ran.add(value));
        this.owned = true;
        this.future.complete("chunk");
        this.owned = false;
        assertFalse(last.isDone());
        teleport.complete("到了");
        assertEquals(List.of("到了"), this.ran);
        assertTrue(this.region.isEmpty());
    }

    /** 外掛自己指定執行緒的，照外掛指定的。 */
    @Test
    void explicitExecutorsAreKept() throws Exception {
        this.future.complete("chunk");
        final Thread[] thread = new Thread[2];
        this.future.thenAcceptAsync(_ -> thread[0] = Thread.currentThread(), Runnable::run).thenRun(() -> thread[1] = Thread.currentThread()).get(5L, TimeUnit.SECONDS);
        assertEquals(Thread.currentThread(), thread[0]);
        assertEquals(Thread.currentThread(), thread[1]);
        assertTrue(this.region.isEmpty());
        assertFalse(this.future.thenAcceptAsync(_ -> {}, Runnable::run) instanceof ChunkFuture);
        assertInstanceOf(ChunkFuture.class, this.future.thenApply(value -> value));
    }

    @Test
    void combinesWithOtherFutures() {
        final ChunkFuture<String> other = new ChunkFuture<>(Runnable::run);
        final CompletableFuture<Void> all = CompletableFuture.allOf(this.future, other);
        this.future.complete("a");
        assertFalse(all.isDone());
        other.complete("b");
        assertTrue(all.isDone());
        assertEquals("ab", this.future.thenCombine(other, String::concat).join());
    }
}
