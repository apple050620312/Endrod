package lightcone.handoff;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnsTest {

    @Test
    void stalledTurnIsNotTakenFromAHandlerThatJustBegan() {
        final Turns turns = new Turns();
        final int stage = turns.release();
        final long later = System.nanoTime() + 100L;
        assertTrue(turns.begin(stage));
        assertFalse(turns.beginIfStalled(later, 10L), "已經有人在處理");
    }

    @Test
    void expiredStageIsIgnoredAfterRetry() {
        final Turns turns = new Turns();
        final int stage = turns.release();
        assertTrue(turns.beginIfStalled(System.nanoTime() + 100L, 10L));
        assertFalse(turns.begin(stage));
        final int retried = turns.release();
        assertFalse(turns.begin(stage));
        assertTrue(turns.begin(retried));
    }

    @Test
    void shutdownTakesOnlyIdleTurns() {
        final Turns turns = new Turns();
        assertFalse(turns.take());
        final int stage = turns.release();
        assertTrue(turns.take());
        assertFalse(turns.begin(stage));
    }

    /** 兩個處理的執行緒，加上一條一直判定停滯的執行緒：任何時刻只能有一條在處理。 */
    @Test
    void onlyOneHandlerAtATime() throws InterruptedException {
        final Turns turns = new Turns();
        final ConcurrentLinkedQueue<Integer> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger inside = new AtomicInteger();
        final AtomicInteger overlaps = new AtomicInteger();
        final AtomicBoolean stop = new AtomicBoolean();
        queue.add(turns.release());
        final Runnable handle = () -> {
            if (inside.incrementAndGet() != 1) {
                overlaps.incrementAndGet();
            }
            Thread.onSpinWait();
            inside.decrementAndGet();
            queue.add(turns.release());
        };
        final Thread[] threads = new Thread[3];
        for (int i = 0; i < threads.length; ++i) {
            final boolean retries = i == 0;
            threads[i] = new Thread(() -> {
                while (!stop.get()) {
                    final Integer stage = retries ? null : queue.poll();
                    if (retries ? turns.beginIfStalled(System.nanoTime(), 0L) : stage != null && turns.begin(stage)) {
                        handle.run();
                    }
                }
            });
            threads[i].start();
        }
        Thread.sleep(500L);
        stop.set(true);
        for (final Thread thread : threads) {
            thread.join();
        }
        assertEquals(0, overlaps.get());
    }
}
