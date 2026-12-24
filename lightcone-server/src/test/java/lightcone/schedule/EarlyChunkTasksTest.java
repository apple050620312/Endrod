package lightcone.schedule;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class EarlyChunkTasksTest {

    @Test
    void remembersEveryWaiterOfTheSameChunk() {
        final ChunkWaits waits = new ChunkWaits();
        assertTrue(waits.isEmpty());
        final Runnable first = waits.add(-3, 7, -3, 7);
        final Runnable second = waits.add(-3, 7, -3, 7);
        first.run();
        first.run(); // 同一個等待結束兩次，不可以影響別人的
        assertTrue(waits.contains(-3, 7));
        assertFalse(waits.contains(7, -3));
        second.run();
        assertTrue(waits.isEmpty());
        waits.add(-3, 7, -3, 7);
        assertTrue(waits.contains(-3, 7));
    }

    @Test
    void remembersOverlappingAreas() {
        final ChunkWaits waits = new ChunkWaits();
        final Runnable first = waits.add(-1, 2, 1, 3);
        final Runnable second = waits.add(1, 3, 2, 3);
        assertTrue(waits.contains(-1, 2));
        assertFalse(waits.contains(2, 2));
        first.run();
        assertFalse(waits.contains(-1, 2));
        assertTrue(waits.contains(1, 3));
        second.run();
        assertTrue(waits.isEmpty());
    }

    @Test
    void startsNoThreadUntilNeeded() {
        final EarlyChunkTasks tasks = new EarlyChunkTasks(8, Thread::new);
        assertTrue(tasks.threads().isEmpty());
        tasks.halt();
        tasks.submit(() -> {});
        assertTrue(tasks.threads().isEmpty());
        assertTrue(tasks.join(1000L));
    }

    @Test
    void keepsWorkingAfterFailuresAndInterrupts() throws Exception {
        final EarlyChunkTasks tasks = new EarlyChunkTasks(1, Thread::new);
        final CountDownLatch done = new CountDownLatch(1);
        tasks.submit(() -> {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("測試");
        });
        tasks.submit(done::countDown);
        assertTrue(done.await(10, TimeUnit.SECONDS));
        tasks.halt();
        assertTrue(tasks.join(10_000L));
    }

    /** 關閉伺服器要等手上的工作做完，之後不可以再有工作碰到世界。 */
    @Test
    void stopsAfterTheCurrentWork() throws Exception {
        final EarlyChunkTasks tasks = new EarlyChunkTasks(16, Thread::new);
        final CountDownLatch running = new CountDownLatch(4);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger later = new AtomicInteger();
        for (int i = 0; i < 4; ++i) {
            tasks.submit(() -> {
                running.countDown();
                try {
                    release.await();
                } catch (final InterruptedException _) {
                    later.incrementAndGet();
                }
            });
        }
        assertTrue(running.await(10, TimeUnit.SECONDS));
        tasks.submit(later::incrementAndGet);
        tasks.halt();
        assertFalse(tasks.join(50L));
        release.countDown();
        assertTrue(tasks.join(10_000L));
        assertEquals(0, later.get());
    }

    @Test
    void usesFewThreads() {
        assertEquals(1, EarlyChunkTasks.threadCount(1));
        assertEquals(1, EarlyChunkTasks.threadCount(4));
        assertEquals(2, EarlyChunkTasks.threadCount(8));
        assertEquals(4, EarlyChunkTasks.threadCount(64));
    }
}
