package lightcone.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 村莊距離的查詢必須看到已經完成的來源變更，而且沒有變更時不必傳播。 */
@Timeout(20)
class VillageDistancesTest {

    @Test
    void idleTickDoesNotPropagate() {
        final VillageDistances distances = new VillageDistances();
        final AtomicInteger propagations = new AtomicInteger();
        distances.tick(propagations::incrementAndGet);
        assertEquals(0, propagations.get());
    }

    @Test
    void readSeesTheFinishedUpdate() {
        final VillageDistances distances = new VillageDistances();
        final AtomicInteger source = new AtomicInteger();
        final AtomicInteger published = new AtomicInteger();
        distances.update(() -> source.set(4));
        final int seen = distances.read(() -> published.set(source.get()), published::get);
        assertEquals(4, seen);
    }

    @Test
    void tickPublishesTheUpdateForLaterReads() {
        final VillageDistances distances = new VillageDistances();
        final AtomicInteger source = new AtomicInteger();
        final AtomicInteger published = new AtomicInteger();
        distances.update(() -> source.set(7));
        distances.tick(() -> published.set(source.get()));
        final AtomicInteger propagations = new AtomicInteger();
        final int seen = distances.read(propagations::incrementAndGet, published::get);
        assertEquals(7, seen);
        assertEquals(0, propagations.get());
    }

    @Test
    void concurrentReadsSeeOnlyPublishedValues() throws Exception {
        final VillageDistances distances = new VillageDistances();
        final AtomicInteger source = new AtomicInteger();
        final AtomicInteger published = new AtomicInteger();
        final int readers = 4;
        final int writes = 200;
        final CyclicBarrier start = new CyclicBarrier(readers + 1);
        final CountDownLatch done = new CountDownLatch(readers);
        final AtomicIntegerArray mismatches = new AtomicIntegerArray(readers);
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < readers; i++) {
            final int index = i;
            final Thread thread = new Thread(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    int last = 0;
                    for (int n = 0; n < writes * 4; n++) {
                        final int seen = distances.read(() -> published.set(source.get()), published::get);
                        if (seen < last) {
                            mismatches.incrementAndGet(index);
                        }
                        last = seen;
                    }
                } catch (final Exception e) {
                    mismatches.incrementAndGet(index);
                } finally {
                    done.countDown();
                }
            });
            threads.add(thread);
            thread.start();
        }
        start.await(5, TimeUnit.SECONDS);
        for (int value = 1; value <= writes; value++) {
            final int next = value;
            distances.update(() -> source.set(next));
            assertEquals(next, distances.read(() -> published.set(source.get()), published::get));
        }
        distances.tick(() -> published.set(source.get()));
        assertTrue(done.await(15, TimeUnit.SECONDS));
        for (final Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(5));
        }
        for (int i = 0; i < readers; i++) {
            assertEquals(0, mismatches.get(i));
        }
        assertEquals(writes, distances.read(() -> published.set(source.get()), published::get));
    }
}
