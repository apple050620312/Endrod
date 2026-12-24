package lightcone.parallel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 隨機情境由種子決定，可用 {@code -Dlightcone.parallel.seed} 與 {@code -Dlightcone.parallel.rounds} 重跑。
 * 種子只固定工作內容，執行緒交錯仍由作業系統決定。
 */
class ParallelPoolStressTest {

    private static final long SEED = Long.getLong("lightcone.parallel.seed", 20_250_925L);
    private static final int ROUNDS = Integer.getInteger("lightcone.parallel.rounds", 40);
    private static final long TIMEOUT = 60;

    @SuppressWarnings("serial")
    private static final class Planned extends RuntimeException {
        final int index;

        Planned(int index) {
            super("項目 " + index, null, false, false);
            this.index = index;
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 4, 8})
    void 多區域同時提交(int workers) throws Throwable {
        for (int round = 0; round < ROUNDS; round++) {
            round(workers, SEED + round * 31L + workers, false, false);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8})
    void 提交途中關閉(int workers) throws Throwable {
        for (int round = 0; round < ROUNDS; round++) {
            round(workers, SEED - round * 31L - workers, true, false);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8})
    void 上限隨機變動(int workers) throws Throwable {
        for (int round = 0; round < ROUNDS; round++) {
            round(workers, SEED + round * 37L + workers, (round & 3) == 0, true);
        }
    }

    /**
     * 每次提高上限前先放寬門檻，降低上限後等到超額的工作者都停下才收緊門檻，
     * 因此任何時刻的工作者數都不能超過門檻。門檻附帶版本編號，觀察期間有變動就不判斷。
     */
    @ParameterizedTest
    @ValueSource(ints = {2, 4, 8})
    void 同時執行的工作者不超過上限(int workers) throws Throwable {
        ParallelPool pool = new ParallelPool(new ParallelConfig(workers, workers, 1, 0), 0);
        AtomicInteger ceiling = new AtomicInteger();
        AtomicInteger checked = new AtomicInteger();
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        List<Watchdog.Task> regions = new ArrayList<>();
        for (int r = 0; r < 3; r++) {
            ParallelRegion region = new ParallelRegion(r);
            regions.add(Watchdog.start("區域 " + r, () -> {
                Thread self = Thread.currentThread();
                WorkKind kind = new WorkKind("test", 1);
                while (!stop.get()) {
                    pool.run(region, kind, 64, i -> {
                        if (Thread.currentThread() == self) {
                            Thread.yield();
                            return;
                        }
                        int before = ceiling.get();
                        int now = inside.incrementAndGet();
                        boolean stable = ceiling.get() == before;
                        int allowed = before & 15;
                        peak.accumulateAndGet(now, Math::max);
                        if ((i & 7) == 0) {
                            Thread.yield();
                        }
                        inside.decrementAndGet();
                        if (stable) {
                            checked.incrementAndGet();
                        }
                        if (stable && now > allowed) {
                            throw new AssertionError("上限 " + allowed + "，實際 " + now);
                        }
                    });
                }
            }));
        }
        try {
            Watchdog.run(TIMEOUT, () -> {
                SplittableRandom random = new SplittableRandom(SEED + workers);
                int limit = 0;
                for (int change = 0; change < ROUNDS * 25; change++) {
                    int target = random.nextInt(workers + 1);
                    int stamped = (change + 1) << 4 | target;
                    if (target > limit) {
                        ceiling.set(stamped);
                        pool.adjustWorkerLimit(target - limit);
                    } else {
                        pool.adjustWorkerLimit(target - limit);
                        while (pool.availableWorkers() < 0) {
                            Thread.yield();
                        }
                        ceiling.set(stamped);
                    }
                    limit = target;
                    LockSupport.parkNanos(random.nextInt(200_000));
                }
            });
        } finally {
            stop.set(true);
        }
        for (Watchdog.Task region : regions) {
            region.join(TIMEOUT);
        }
        assertTrue(checked.get() > 100 && peak.get() > 1, "工作者幾乎沒有參與，測試沒有意義");
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
    }

    /**
     * 兩個項目互相等待，所以每一批都必須有工作者加入。漏喚醒平常只會變慢，在這裡會逾時。
     * 隨機延遲讓提交或提高上限的時間點掃過工作者正要休眠的瞬間。
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void 工作者正要休眠時不會漏掉喚醒(boolean byLimit) throws Throwable {
        ParallelPool pool = new ParallelPool(new ParallelConfig(1, 1, 1, 0), byLimit ? 0 : 1);
        ParallelRegion region = new ParallelRegion("A");
        WorkKind kind = new WorkKind("test", 1);
        SplittableRandom random = new SplittableRandom(SEED);
        Watchdog.run(TIMEOUT, () -> {
            Thread self = Thread.currentThread();
            AtomicInteger arrived = new AtomicInteger();
            for (int n = 0; n < ROUNDS * 5_000; n++) {
                int delay = random.nextInt(400);
                arrived.set(0);
                if (!byLimit) {
                    spin(delay);
                }
                pool.run(region, kind, 2, i -> {
                    if (byLimit && Thread.currentThread() == self) {
                        spin(delay);
                        pool.adjustWorkerLimit(1);
                    }
                    arrived.incrementAndGet();
                    long start = System.nanoTime();
                    while (arrived.get() < 2) {
                        Thread.onSpinWait();
                        if (System.nanoTime() - start > 10_000_000_000L) {
                            throw new AssertionError("工作者沒有被喚醒");
                        }
                    }
                });
                if (byLimit) {
                    pool.adjustWorkerLimit(-1);
                }
            }
        });
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
    }

    private static void spin(int times) {
        for (int i = 0; i < times; i++) {
            Thread.onSpinWait();
        }
    }

    /** 多條執行緒同時成對增減，結束後上限必須回到原值。 */
    @Test
    void 多條執行緒同時調整上限不會走樣() throws Throwable {
        ParallelPool pool = new ParallelPool(new ParallelConfig(2, 2, 1, 0), 4);
        ParallelRegion region = new ParallelRegion("A");
        WorkKind kind = new WorkKind("test", 1);
        List<Watchdog.Task> schedulers = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            schedulers.add(Watchdog.start("排程 " + t, () -> {
                for (int n = 0; n < ROUNDS * 1_000; n++) {
                    pool.adjustWorkerLimit(-1);
                    pool.adjustWorkerLimit(1);
                }
            }));
        }
        Watchdog.run(TIMEOUT, () -> {
            int[] values = new int[16];
            for (int n = 1; n <= ROUNDS * 50; n++) {
                pool.run(region, kind, values.length, i -> values[i]++);
                for (int value : values) {
                    assertEquals(n, value);
                }
            }
        });
        for (Watchdog.Task scheduler : schedulers) {
            scheduler.join(TIMEOUT);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
        assertEquals(4, pool.availableWorkers());
    }

    @Test
    void 極短的批次連續提交不會遺失喚醒() throws Throwable {
        ParallelPool pool = new ParallelPool(new ParallelConfig(2, 2, 1, 0));
        ParallelRegion region = new ParallelRegion("A");
        WorkKind kind = new WorkKind("test", 1);
        Watchdog.run(TIMEOUT, () -> {
            int[] values = new int[3];
            for (int n = 1; n <= ROUNDS * 2_500; n++) {
                pool.run(region, kind, 3, i -> values[i]++);
                if (values[0] != n || values[1] != n || values[2] != n) {
                    throw new AssertionError("第 " + n + " 批的寫入不完整");
                }
            }
        });
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
    }

    private static void round(int workers, long seed, boolean closeMidway, boolean varyLimit) throws Throwable {
        SplittableRandom random = new SplittableRandom(seed);
        ParallelConfig config = new ParallelConfig(workers, random.nextInt(1, Math.max(2, workers + 1)),
            random.nextInt(1, 20_000), random.nextInt(0, 20_000));
        ParallelPool pool = new ParallelPool(config);
        WorkKind shared = new WorkKind("shared", random.nextInt(1, 10_000));
        int regions = random.nextInt(1, 7);

        List<Watchdog.Task> tasks = new ArrayList<>();
        for (int r = 0; r < regions; r++) {
            SplittableRandom own = random.split();
            tasks.add(Watchdog.start("種子 " + seed + " 區域 " + r, () -> callRepeatedly(pool, shared, own)));
        }
        AtomicBoolean regionsDone = new AtomicBoolean();
        Watchdog.Task limiter = null;
        if (varyLimit) {
            SplittableRandom own = random.split();
            limiter = Watchdog.start("種子 " + seed + " 上限", () -> changeLimit(pool, workers, own, regionsDone));
        }
        if (closeMidway) {
            LockSupport.parkNanos(random.nextInt(0, 2_000_000));
            pool.shutdown();
        }
        for (Watchdog.Task task : tasks) {
            task.join(TIMEOUT);
        }
        regionsDone.set(true);
        if (limiter != null) {
            limiter.join(TIMEOUT);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(TIMEOUT, TimeUnit.SECONDS), "工作者沒有結束，種子 " + seed);
    }

    /** 刻意讓上限偶爾為負或超過工作者數。 */
    private static void changeLimit(ParallelPool pool, int workers, SplittableRandom random, AtomicBoolean stop) {
        int limit = workers;
        while (!stop.get()) {
            int target = random.nextInt(-2, workers + 3);
            pool.adjustWorkerLimit(target - limit);
            limit = target;
            LockSupport.parkNanos(random.nextInt(100_000));
        }
    }

    private static void callRepeatedly(ParallelPool pool, WorkKind kind, SplittableRandom random) {
        ParallelRegion region = new ParallelRegion(new Object());
        for (int call = 0; call < 25; call++) {
            int count = random.nextInt(0, 400);
            long itemSeed = random.nextLong();
            boolean failing = random.nextInt(4) == 0;
            boolean slow = random.nextInt(8) == 0;
            int firstFailure = count;
            long[] expected = new long[count];
            for (int i = 0; i < count; i++) {
                expected[i] = value(itemSeed, i);
                if (failing && firstFailure == count && fails(itemSeed, i)) {
                    firstFailure = i;
                }
            }

            // 刻意使用一般陣列：呼叫結束後看得到所有寫入，必須由工作池自己保證。
            long[] results = new long[count];
            int[] hits = new int[count];
            int thrown = count;
            try {
                pool.run(region, kind, count, i -> {
                    if (ParallelRegion.current() != region) {
                        throw new AssertionError("區域標示錯誤");
                    }
                    hits[i]++;
                    if (slow && (value(itemSeed, i) & 63) == 0) {
                        LockSupport.parkNanos(50_000);
                    }
                    if (failing && fails(itemSeed, i)) {
                        throw new Planned(i);
                    }
                    if ((i & 127) == 5) {
                        long[] nested = new long[8];
                        pool.run(region, kind, nested.length, j -> nested[j] = value(itemSeed, i));
                        results[i] = nested[7];
                    } else {
                        results[i] = value(itemSeed, i);
                    }
                });
            } catch (Planned e) {
                thrown = e.index;
            }

            assertEquals(firstFailure, thrown, "丟出的不是索引最小的例外");
            assertNull(ParallelRegion.current());
            for (int i = 0; i < count; i++) {
                if (i < firstFailure) {
                    assertEquals(1, hits[i]);
                    assertEquals(expected[i], results[i]);
                } else {
                    assertTrue(hits[i] <= 1);
                }
            }
        }
    }

    private static long value(long seed, int index) {
        long z = seed + index * 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static boolean fails(long seed, int index) {
        return (value(seed, index) & 0xFF00) == 0;
    }
}
