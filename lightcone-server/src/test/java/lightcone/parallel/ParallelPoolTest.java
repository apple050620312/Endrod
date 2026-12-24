package lightcone.parallel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ParallelPoolTest {

    private static final long TIMEOUT = 20;

    private final WorkKind kind = new WorkKind("test", 1_000);
    private final ParallelRegion region = new ParallelRegion("A");
    private ParallelPool pool;

    /** 每包一個項目、一律平行，讓測試能精確控制小包。 */
    private ParallelPool eager(int workers, int perRegion) {
        pool = new ParallelPool(new ParallelConfig(workers, perRegion, 1, 0));
        return pool;
    }

    @AfterEach
    void 工作者都要能結束() throws InterruptedException {
        if (pool != null) {
            pool.shutdown();
            assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(TIMEOUT, TimeUnit.SECONDS), "等不到預期的狀態");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** 等到執行緒停在沒有期限的等待。項目裡的等待都有期限，所以這時一定是在等其他小包。 */
    private static void awaitParked(Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT);
        while (thread.getState() != Thread.State.WAITING) {
            assertTrue(System.nanoTime() - deadline < 0L, "呼叫者一直沒有停下來等");
            Thread.onSpinWait();
        }
    }

    private static void sleepMillis(long millis) {
        // 前一步的 latch 可能晚一點才 unpark，留下的許可會讓 parkNanos 立刻結束
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        for (long left; (left = end - System.nanoTime()) > 0L;) {
            LockSupport.parkNanos(left);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 4, 8})
    void 每個項目剛好執行一次且結果依索引存放(int workers) throws Throwable {
        eager(workers, Math.max(1, workers));
        Watchdog.run(TIMEOUT, () -> {
            for (int count : new int[] {0, 1, 2, 3, 63, 64, 65, 1_000}) {
                int[] hits = new int[count];
                pool.run(region, kind, count, i -> hits[i]++);
                assertTrue(Arrays.stream(hits).allMatch(h -> h == 1));

                Integer[] results = new Integer[count + 1];
                pool.compute(region, kind, count, results, i -> i * 31);
                Integer[] expected = new Integer[count + 1];
                Arrays.setAll(expected, i -> i < count ? i * 31 : null);
                assertArrayEquals(expected, results);
            }
        });
    }

    @Test
    void 呼叫者自己也參與計算() throws Throwable {
        eager(2, 2);
        Watchdog.run(TIMEOUT, () -> {
            Set<Thread> threads = ConcurrentHashMap.newKeySet();
            CountDownLatch allInside = new CountDownLatch(3);
            pool.run(region, kind, 3, i -> {
                threads.add(Thread.currentThread());
                allInside.countDown();
                await(allInside);
            });
            assertEquals(3, threads.size());
            assertTrue(threads.contains(Thread.currentThread()));
        });
    }

    @Test
    void 工作者全忙時不必等它們() throws Throwable {
        eager(2, 2);
        CountDownLatch workersBusy = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        Watchdog.Task blocker = Watchdog.start("占滿工作者的區域", () -> pool.run(region, kind, 3, i -> {
            workersBusy.countDown();
            await(release);
        }));
        await(workersBusy);
        try {
            Watchdog.run(TIMEOUT, () -> {
                Thread self = Thread.currentThread();
                pool.run(new ParallelRegion("B"), kind, 100, i -> assertSame(self, Thread.currentThread()));
            });
        } finally {
            release.countDown();
        }
        blocker.join(TIMEOUT);
    }

    @Test
    void 巢狀呼叫在目前執行緒依序執行() throws Throwable {
        eager(2, 2);
        Watchdog.run(TIMEOUT, () -> pool.run(region, kind, 20, i -> {
            Thread self = Thread.currentThread();
            List<Integer> order = new ArrayList<>();
            pool.run(region, kind, 50, j -> {
                assertSame(self, Thread.currentThread());
                assertSame(region, ParallelRegion.current());
                order.add(j);
            });
            assertEquals(IntStream.range(0, 50).boxed().toList(), order);
            assertSame(region, ParallelRegion.current());
        }));
    }

    @Test
    void 巢狀呼叫不能代表另一個區域() throws Throwable {
        eager(0, 1);
        ParallelRegion other = new ParallelRegion("B");
        Watchdog.run(TIMEOUT, () -> assertThrows(IllegalStateException.class,
            () -> pool.run(region, kind, 1, i -> pool.run(other, kind, 1, j -> { }))));
    }

    @Test
    void 小工作量留在呼叫者執行緒() throws Throwable {
        pool = new ParallelPool(ParallelConfig.withWorkers(2));
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            pool.run(region, new WorkKind("cheap", 10), 100, i -> assertSame(self, Thread.currentThread()));
            assertEquals(1, pool.stats().sequentialCalls());
            assertEquals(0, pool.stats().parallelCalls());
        });
    }

    @Test
    void 單一區域占用的工作者數有上限() throws Throwable {
        eager(4, 2);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            AtomicInteger inside = new AtomicInteger();
            AtomicInteger peak = new AtomicInteger();
            pool.run(region, kind, 60, i -> {
                if (Thread.currentThread() != self) {
                    peak.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    sleepMillis(2);
                    inside.decrementAndGet();
                } else {
                    sleepMillis(2);
                }
            });
            assertEquals(2, peak.get());
        });
    }

    @Test
    void 後到的區域也分得到工作者() throws Throwable {
        eager(2, 2);
        ParallelRegion late = new ParallelRegion("B");
        AtomicBoolean stop = new AtomicBoolean();
        CountDownLatch busy = new CountDownLatch(3);
        Watchdog.Task farm = Watchdog.start("大農場", () -> pool.run(region, kind, 1_000_000, i -> {
            busy.countDown();
            if (!stop.get()) {
                sleepMillis(1);
            }
        }));
        await(busy);
        try {
            Watchdog.run(TIMEOUT, () -> {
                Thread self = Thread.currentThread();
                AtomicInteger helped = new AtomicInteger();
                pool.run(late, kind, 100, i -> {
                    if (Thread.currentThread() != self) {
                        helped.incrementAndGet();
                    }
                    sleepMillis(1);
                });
                assertTrue(helped.get() >= 20, "工作者只做了 " + helped.get() + " 包");
            });
        } finally {
            stop.set(true);
        }
        farm.join(TIMEOUT);
    }

    @Test
    void 同時呼叫的區域超過登記欄位時仍會完成() throws Throwable {
        eager(1, 1);
        int regions = 100;
        CountDownLatch allInside = new CountDownLatch(regions);
        List<Watchdog.Task> tasks = new ArrayList<>();
        for (int r = 0; r < regions; r++) {
            ParallelRegion own = new ParallelRegion(r);
            tasks.add(Watchdog.start("區域 " + r, () -> {
                AtomicBoolean entered = new AtomicBoolean();
                int[] hits = new int[50];
                pool.run(own, kind, hits.length, i -> {
                    hits[i]++;
                    if (entered.compareAndSet(false, true)) {
                        allInside.countDown();
                        await(allInside);
                    }
                });
                assertTrue(Arrays.stream(hits).allMatch(h -> h == 1));
            }));
        }
        for (Watchdog.Task task : tasks) {
            task.join(TIMEOUT);
        }
    }

    @Test
    void 丟出索引最小的例外並等已開始的小包結束() throws Throwable {
        eager(2, 2);
        Watchdog.run(TIMEOUT, () -> {
            for (int round = 0; round < 50; round++) {
                CountDownLatch laterFailed = new CountDownLatch(1);
                AtomicInteger running = new AtomicInteger();
                Throwable thrown = assertThrows(IllegalArgumentException.class, () -> pool.run(region, kind, 1_000, i -> {
                    running.incrementAndGet();
                    try {
                        if (i == 0) {
                            await(laterFailed);
                            sleepMillis(1);
                            throw new IllegalArgumentException("0");
                        }
                        laterFailed.countDown();
                        throw new IllegalStateException(Integer.toString(i));
                    } finally {
                        running.decrementAndGet();
                    }
                }));
                assertEquals("0", thrown.getMessage());
                assertEquals(0, running.get());
                assertNull(ParallelRegion.current());
            }
            int[] hits = new int[100];
            pool.run(region, kind, hits.length, i -> hits[i]++);
            assertTrue(Arrays.stream(hits).allMatch(h -> h == 1));
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void 例外原樣丟出包含Error與受檢例外(int workers) throws Throwable {
        eager(workers, 2);
        Watchdog.run(TIMEOUT, () -> {
            for (Throwable original : List.of(new IOException(), new StackOverflowError(), new RuntimeException())) {
                assertSame(original, assertThrows(Throwable.class,
                    () -> pool.run(region, kind, 10, i -> ParallelPoolTest.<RuntimeException>sneakyThrow(original))));
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void 計算期間查得到區域且離開後清除(int workers) throws Throwable {
        eager(workers, 2);
        Watchdog.run(TIMEOUT, () -> {
            assertNull(ParallelRegion.current());
            assertFalse(ParallelRegion.isReadOnlyPhase());
            pool.run(region, kind, 100, i -> {
                assertSame(region, ParallelRegion.current());
                assertEquals("A", ParallelRegion.current().owner());
                assertTrue(ParallelRegion.isReadOnlyPhase());
            });
            assertNull(ParallelRegion.current());
            assertFalse(ParallelRegion.isReadOnlyPhase());
        });
    }

    @Test
    void 呼叫者被中斷時仍做完並保留中斷旗標() throws Throwable {
        eager(1, 1);
        Watchdog.run(TIMEOUT, () -> {
            CountDownLatch workerInside = new CountDownLatch(1);
            Thread self = Thread.currentThread();
            AtomicInteger finished = new AtomicInteger();
            self.interrupt();
            pool.run(region, kind, 2, i -> {
                if (Thread.currentThread() == self) {
                    boolean flagged = Thread.interrupted();
                    await(workerInside);
                    if (flagged) {
                        self.interrupt();
                    }
                } else {
                    workerInside.countDown();
                    sleepMillis(50);
                }
                finished.incrementAndGet();
            });
            assertEquals(2, finished.get());
            assertTrue(Thread.interrupted());
        });
    }

    @Test
    void 項目留下的中斷旗標不會帶到下一包() throws Throwable {
        eager(1, 1);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            AtomicInteger leaked = new AtomicInteger();
            pool.run(region, kind, 40, i -> {
                if (Thread.currentThread() != self) {
                    if (Thread.currentThread().isInterrupted()) {
                        leaked.incrementAndGet();
                    }
                    Thread.currentThread().interrupt();
                } else {
                    sleepMillis(1);
                }
            });
            assertEquals(0, leaked.get());
        });
    }

    @Test
    void 關閉後仍可依序完成() throws Throwable {
        eager(2, 2);
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            int[] hits = new int[100];
            pool.run(region, kind, hits.length, i -> {
                assertSame(self, Thread.currentThread());
                hits[i]++;
            });
            assertTrue(Arrays.stream(hits).allMatch(h -> h == 1));
        });
    }

    @Test
    void 計算途中關閉時呼叫者自行做完() throws Throwable {
        eager(2, 2);
        Watchdog.run(TIMEOUT, () -> {
            CountDownLatch started = new CountDownLatch(3);
            int[] hits = new int[200];
            pool.run(region, kind, hits.length, i -> {
                hits[i]++;
                started.countDown();
                await(started);
                if (i == 0) {
                    pool.shutdown();
                }
            });
            assertTrue(Arrays.stream(hits).allMatch(h -> h == 1));
        });
    }

    @Test
    void 統計分開記錄各類時間() throws Throwable {
        eager(1, 1);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            CountDownLatch bothInside = new CountDownLatch(2);
            pool.run(region, kind, 2, i -> {
                bothInside.countDown();
                await(bothInside);
                if (Thread.currentThread() != self) {
                    // 等呼叫者做完自己的部分、真的停下來等之後才開始計時；只比誰睡得久的話，機器忙碌時順序會反過來
                    awaitParked(self);
                }
                sleepMillis(20);
            });
            pool.run(region, kind, 1, i -> sleepMillis(10));

            ParallelStats.Snapshot stats = region.stats();
            assertEquals(pool.stats(), stats);
            assertEquals(1, stats.parallelCalls());
            assertEquals(1, stats.sequentialCalls());
            assertTrue(stats.computeNanos() >= 15_000_000L, stats.toString());
            assertTrue(stats.waitNanos() >= 15_000_000L, stats.toString());
            assertTrue(stats.workerNanos() >= 35_000_000L, stats.toString());
            assertTrue(stats.sequentialNanos() >= 8_000_000L, stats.toString());
            assertTrue(stats.dispatchNanos() > 0, stats.toString());

            assertEquals(0, stats.limitedHelps(), stats.toString());

            pool.run(new ParallelRegion("B"), kind, 1, i -> { });
            assertEquals(stats, region.stats());
            assertEquals(2, pool.stats().sequentialCalls());
        });
    }

    @Test
    void 有區域達到單區上限時其餘工作者會支援新區域() throws Throwable {
        eager(2, 1);
        ParallelRegion late = new ParallelRegion("B");
        Watchdog.run(TIMEOUT, () -> {
            for (int round = 0; round < 200; round++) {
                CountDownLatch firstBusy = new CountDownLatch(2);
                CountDownLatch everyoneBusy = new CountDownLatch(4);
                IntConsumer task = i -> {
                    firstBusy.countDown();
                    everyoneBusy.countDown();
                    await(everyoneBusy);
                };
                Watchdog.Task first = Watchdog.start("先到的區域", () -> pool.run(region, kind, 10, task));
                await(firstBusy);
                pool.run(late, kind, 10, task);
                first.join(TIMEOUT);
            }
        });
    }

    @Test
    void 上限為零時由呼叫者依序做完並留下統計() throws Throwable {
        pool = new ParallelPool(new ParallelConfig(2, 2, 1, 0), 0);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            // 工作者剛啟動時可能還沒進入閒置，因此重複到統計看得到為止。
            while (region.stats().limitedHelps() == 0) {
                List<Integer> order = new ArrayList<>();
                pool.run(region, kind, 50, i -> {
                    assertSame(self, Thread.currentThread());
                    order.add(i);
                });
                assertEquals(IntStream.range(0, 50).boxed().toList(), order);
            }
            assertEquals(0, region.stats().workerNanos());
        });
    }

    @Test
    void 上限在批次進行中提高時會喚醒工作者() throws Throwable {
        pool = new ParallelPool(new ParallelConfig(4, 4, 1, 0), 0);
        Watchdog.run(TIMEOUT, () -> {
            for (int round = 0; round < 200; round++) {
                Thread self = Thread.currentThread();
                CountDownLatch workersInside = new CountDownLatch(3);
                pool.run(region, kind, 100, i -> {
                    if (Thread.currentThread() != self) {
                        workersInside.countDown();
                        await(workersInside);
                    } else if (i == 10) {
                        assertEquals(3, workersInside.getCount());
                        pool.adjustWorkerLimit(3);
                        await(workersInside);
                    }
                });
                pool.adjustWorkerLimit(-3);
            }
        });
    }

    @Test
    void 上限長時間為零後恢復() throws Throwable {
        pool = new ParallelPool(new ParallelConfig(2, 2, 1, 0), 0);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
            while (System.nanoTime() < end) {
                pool.run(region, kind, 20, i -> assertSame(self, Thread.currentThread()));
                sleepMillis(5);
            }
            pool.adjustWorkerLimit(2);
            CountDownLatch allInside = new CountDownLatch(3);
            pool.run(region, kind, 3, i -> {
                allInside.countDown();
                await(allInside);
            });
        });
    }

    @Test
    void 上限降低後做完手上的小包就停下() throws Throwable {
        eager(3, 3);
        Watchdog.run(TIMEOUT, () -> {
            for (int round = 0; round < 50; round++) {
                Thread self = Thread.currentThread();
                CountDownLatch allInside = new CountDownLatch(4);
                CountDownLatch lowered = new CountDownLatch(1);
                AtomicInteger inside = new AtomicInteger();
                AtomicInteger peak = new AtomicInteger();
                pool.run(region, kind, 60, i -> {
                    if (i < 4) {
                        allInside.countDown();
                        await(allInside);
                        if (Thread.currentThread() == self) {
                            pool.adjustWorkerLimit(-2);
                            lowered.countDown();
                        }
                        await(lowered);
                    } else if (Thread.currentThread() != self) {
                        peak.accumulateAndGet(inside.incrementAndGet(), Math::max);
                        LockSupport.parkNanos(20_000);
                        inside.decrementAndGet();
                    } else {
                        LockSupport.parkNanos(20_000);
                    }
                });
                assertTrue(peak.get() <= 1, "上限為 1 時有 " + peak.get() + " 個工作者");
                pool.adjustWorkerLimit(2);
            }
        });
    }

    @Test
    void 參數錯誤會直接回報() {
        eager(0, 1);
        assertThrows(IllegalArgumentException.class, () -> pool.run(region, kind, -1, i -> { }));
        assertThrows(NullPointerException.class, () -> pool.run(null, kind, 1, i -> { }));
        assertThrows(IllegalArgumentException.class,
            () -> pool.compute(region, kind, 2, new Object[1], i -> i));
    }
}
