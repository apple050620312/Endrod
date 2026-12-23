package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 四條執行緒 tick，同時隨機換區、合併、分割、上下線，最後和模型自己的總數核對。 */
class ConcurrentStressTest {

    private static final int THREADS = 4;
    private static final int NAMES = 60;
    private static final int WINDOWS = 24;
    private static final long WINDOW = 500_000_000L;
    private static final long POLL = 50_000_000L;

    /** 一個名稱的獨立總計。 */
    private static final class Truth {
        final AtomicLong ticks = new AtomicLong();
        final AtomicLong sessions = new AtomicLong();
        final AtomicLong changes = new AtomicLong();
    }

    private static final class Bot {
        final PlayerCounter counter;
        final Truth truth;
        long lastKey = RegionKeys.NONE;

        Bot(final PlayerCounter counter, final Truth truth) {
            this.counter = counter;
            this.truth = truth;
        }
    }

    private static final class Region {
        final long key;
        final AtomicInteger busy = new AtomicInteger();
        final List<Bot> bots = new ArrayList<>();
        volatile int players;

        Region(final long key) {
            this.key = key;
        }
    }

    private static final class World implements RegionSource {
        final Map<Long, Region> regions = new ConcurrentHashMap<>();
        final AtomicLong nextId = new AtomicLong();

        Region create() {
            final Region region = new Region(RegionKeys.of(0, this.nextId.getAndIncrement()));
            this.regions.put(region.key, region);
            return region;
        }

        @Override
        public String kind() {
            return "folia";
        }

        @Override
        public long currentRegionKey() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void snapshot(final Visitor visitor) {
            // 這裡每秒 tick 上千次，取樣時間與計數之間可能差好幾個 tick，所以不提供伺服器計數
            this.regions.values().forEach(region -> visitor.visit(region.key, -1L, region.players, 0, 0));
        }
    }

    private final World world = new World();
    private final PlayerRegistry registry = new PlayerRegistry();
    private final TickLog log = new TickLog();
    private final ReentrantReadWriteLock topology = new ReentrantReadWriteLock(true);
    private final Truth[] truths = new Truth[NAMES];
    private final boolean[] online = new boolean[NAMES];
    private final AtomicLong regionTicks = new AtomicLong();
    private final AtomicLong regionNanos = new AtomicLong();
    private final AtomicLong topologyChanges = new AtomicLong();
    private volatile boolean stop;

    @ParameterizedTest
    @ValueSource(longs = {1L, 2L, 3L})
    void totalsMatch(final long seed) throws InterruptedException {
        for (int i = 0; i < NAMES; ++i) {
            this.truths[i] = new Truth();
        }
        for (int i = 0; i < 12; ++i) {
            this.world.create();
        }
        final WindowAggregator aggregator =
            new WindowAggregator(this.world, this.registry, this.log, System::nanoTime);
        aggregator.begin();

        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < THREADS; ++i) {
            final SplittableRandom random = new SplittableRandom(seed * 31L + i);
            final Thread thread = new Thread(() -> this.work(random));
            thread.setUncaughtExceptionHandler((ignored, error) -> failure.set(error));
            threads.add(thread);
            thread.start();
        }

        final List<WindowResult> results = new ArrayList<>();
        final long start = System.nanoTime();
        try {
            for (int window = 1; window <= WINDOWS; ++window) {
                for (long poll = POLL; poll < WINDOW; poll += POLL) {
                    sleepUntil(start + (window - 1) * WINDOW + poll);
                    aggregator.poll();
                }
                sleepUntil(start + window * WINDOW);
                aggregator.boundary();
                sleepUntil(System.nanoTime() + 5_000_000L);
                results.add(aggregator.settle());
            }
        } finally {
            this.stop = true;
            for (final Thread thread : threads) {
                thread.join();
            }
        }
        // 停止後再收兩格，所有晚到的紀錄都必須已經分配
        for (int i = 0; i < 2; ++i) {
            aggregator.boundary();
            results.add(aggregator.settle());
        }
        assertNull(failure.get());
        this.verify(results);
    }

    private static void sleepUntil(final long nanos) {
        for (long left; (left = nanos - System.nanoTime()) > 0L;) {
            LockSupport.parkNanos(left);
        }
    }

    private void work(final SplittableRandom random) {
        while (!this.stop) {
            if (random.nextInt(1000) == 0) {
                this.changeTopology(random);
            }
            this.topology.readLock().lock();
            try {
                final List<Region> regions = List.copyOf(this.world.regions.values());
                final Region region = regions.get(random.nextInt(regions.size()));
                if (region.busy.compareAndSet(0, 1)) {
                    this.tick(region, random);
                    region.busy.setRelease(0);
                }
            } finally {
                this.topology.readLock().unlock();
            }
            // parkNanos 在部分系統上至少睡 1 毫秒以上，負載會太小
            for (final long until = System.nanoTime() + random.nextInt(60_000); System.nanoTime() - until < 0L;) {
                Thread.onSpinWait();
            }
        }
    }

    private void tick(final Region region, final SplittableRandom random) {
        final long begin = System.nanoTime();
        for (final Bot bot : region.bots) {
            bot.counter.onTick(region.key, 0.0, 0.0);
            bot.truth.ticks.incrementAndGet();
            if (bot.lastKey == RegionKeys.NONE) {
                bot.truth.sessions.incrementAndGet();
            } else if (bot.lastKey != region.key) {
                bot.truth.changes.incrementAndGet();
            }
            bot.lastKey = region.key;
        }
        for (int spins = random.nextInt(200); spins > 0; --spins) {
            Thread.onSpinWait();
        }
        final long end = System.nanoTime();
        this.log.record(region.key, end, end - begin);
        this.regionTicks.incrementAndGet();
        this.regionNanos.addAndGet(end - begin);
    }

    /** 真正的伺服器也只在相關 region 都沒有執行時才改變結構。 */
    private void changeTopology(final SplittableRandom random) {
        this.topology.writeLock().lock();
        try {
            this.topologyChanges.incrementAndGet();
            final List<Region> regions = List.copyOf(this.world.regions.values());
            final Region first = regions.get(random.nextInt(regions.size()));
            final Region second = regions.get(random.nextInt(regions.size()));
            switch (random.nextInt(5)) {
                case 0 -> { // 合併
                    if (first != second && regions.size() > 4) {
                        this.world.regions.remove(second.key);
                        first.bots.addAll(second.bots);
                    }
                }
                case 1 -> { // 分割成兩個新的 region
                    if (regions.size() < 24) {
                        this.world.regions.remove(first.key);
                        final Region left = this.world.create();
                        final Region right = this.world.create();
                        first.bots.forEach(bot -> (random.nextBoolean() ? left : right).bots.add(bot));
                        left.players = left.bots.size();
                        right.players = right.bots.size();
                    }
                }
                case 2 -> { // 玩家換區
                    if (first != second && !first.bots.isEmpty()) {
                        second.bots.add(first.bots.removeLast());
                    }
                }
                case 3 -> { // 離線
                    if (!first.bots.isEmpty()) {
                        final Bot bot = first.bots.removeLast();
                        bot.counter.onLeave();
                        this.online[Integer.parseInt(bot.counter.name().substring(1))] = false;
                    }
                }
                default -> { // 上線
                    final int index = random.nextInt(NAMES);
                    if (!this.online[index]) {
                        this.online[index] = true;
                        final Bot bot = new Bot(new PlayerCounter(name(index), System::nanoTime), this.truths[index]);
                        this.registry.add(bot.counter);
                        first.bots.add(bot);
                    }
                }
            }
            first.players = first.bots.size();
            second.players = second.bots.size();
        } finally {
            this.topology.writeLock().unlock();
        }
    }

    private static String name(final int index) {
        return String.format("b%04d", index);
    }

    private void verify(final List<WindowResult> results) {
        final Map<String, long[]> players = new HashMap<>();
        long samples = 0L;
        long sampleNanos = 0L;
        long clipped = 0L;
        for (final WindowResult result : results) {
            assertNull(result.problem());
            final Map<Long, RegionRow> rows = new HashMap<>();
            for (final RegionRow row : result.regions()) {
                assertNull(rows.put(row.regionKey(), row), "同一格重複的 region");
                assertEquals(row.ticks(), row.samples().length);
                samples += row.ticks();
                for (final long sample : row.samples()) {
                    sampleNanos += sample;
                }
            }
            clipped += result.clippedTicks();
            sampleNanos += result.clippedNanos();
            for (final PlayerRow row : result.players()) {
                assertTrue(rows.containsKey(row.regionKey()), "玩家的 region 沒有對應的資料");
                final long[] total = players.computeIfAbsent(row.player(), ignored -> new long[2]);
                total[0] += row.ticks();
                total[1] += row.regionChanges();
            }
        }
        assertEquals(this.regionTicks.get(), samples + clipped);
        assertEquals(this.regionNanos.get(), sampleNanos);
        long playerTicks = 0L;
        for (int i = 0; i < NAMES; ++i) {
            final long[] total = players.getOrDefault(name(i), new long[2]);
            // 每次上線的第一個 tick 是計時起點，不算在內
            assertEquals(this.truths[i].ticks.get() - this.truths[i].sessions.get(), total[0], name(i));
            assertEquals(this.truths[i].changes.get(), total[1], name(i));
            playerTicks += total[0];
        }
        assertEquals(0L, this.log.overflow());
        assertTrue(playerTicks > 100_000L && this.topologyChanges.get() > 100L, "負載太小，沒有測到東西");
        System.out.printf("region tick %d（其中 %d 個不在快照之間），玩家 tick %d，結構變動 %d 次%n",
            this.regionTicks.get(), clipped, playerTicks, this.topologyChanges.get());
    }
}
