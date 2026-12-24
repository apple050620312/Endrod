package lightcone.parallel;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/**
 * 把一個區域的唯讀計算分給多條執行緒。
 *
 * <p>呼叫者自己也領小包，只等待已經有人開始執行的小包，因此工作者全忙、數量為零或已關閉時仍能完成。
 * 計算不得等待其他區域或其他項目的進度。
 */
public final class ParallelPool {

    /** 同時登記的批次上限；登記不到的呼叫者會自己做完。 */
    private static final int SLOTS = 64;
    private static final long SPIN_NANOS = 20_000L;

    private final ParallelConfig config;
    private final AtomicReferenceArray<Batch> slots = new AtomicReferenceArray<>(SLOTS);
    private final Worker[] workers;
    private final ParallelStats stats = new ParallelStats();
    private final AtomicInteger registered = new AtomicInteger();
    /** 上限減去正在幫忙的工作者數。上限降低後可能暫時是負數，等工作者做完手上的小包才回升。 */
    private final AtomicInteger permits;
    private volatile boolean shutdown;

    /** 工作者總數只受設定限制。 */
    public ParallelPool(ParallelConfig config) {
        this(config, config.workers());
    }

    /**
     * @param initialWorkerLimit 同時幫忙的工作者總數上限的初始值，之後用 {@link #adjustWorkerLimit} 增減
     */
    public ParallelPool(ParallelConfig config, int initialWorkerLimit) {
        this.config = config;
        this.permits = new AtomicInteger(initialWorkerLimit);
        this.workers = new Worker[config.workers()];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Worker(i);
        }
        try {
            for (Worker worker : workers) {
                worker.start();
            }
        } catch (Throwable t) {
            shutdown();
            throw t;
        }
    }

    /**
     * 對 {@code 0} 到 {@code count - 1} 各執行一次 {@code task}，全部完成才結束。
     *
     * <p>呼叫結束後，呼叫者看得到所有項目的寫入。項目丟出例外時，尚未開始的小包會取消，等已開始的小包結束後
     * 原樣丟出索引最小的例外；此時索引較大的項目可能已經執行，也可能沒有。
     *
     * <p>在計算期間再次呼叫時，會直接在目前執行緒依序執行。
     */
    public void run(ParallelRegion region, WorkKind kind, int count, IntConsumer task) {
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(task, "task");
        if (count < 0) {
            throw new IllegalArgumentException("項目數不能是負數：" + count);
        }
        if (count == 0) {
            return;
        }

        ParallelRegion.Phase phase = ParallelRegion.phase();
        if (phase.region != null) {
            if (phase.region != region) {
                throw new IllegalStateException("正在替 " + phase.region + " 計算，不能改為代表 " + region);
            }
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            return;
        }

        int chunkSize = config.chunkSize(kind.estimatedNanosPerItem(), count);
        if (chunkSize == count || workers.length == 0 || shutdown) {
            runSequential(phase, region, kind, count, task);
        } else {
            runParallel(phase, region, kind, count, task, chunkSize);
        }
    }

    /** 平行計算並依索引存入 {@code results}；呼叫者再依自己的固定順序寫回。 */
    public <T> void compute(ParallelRegion region, WorkKind kind, int count, T[] results,
                            IntFunction<? extends T> function) {
        if (count > results.length) {
            throw new IllegalArgumentException("結果陣列長度 " + results.length + " 小於項目數 " + count);
        }
        run(region, kind, count, i -> results[i] = function.apply(i));
    }

    /**
     * 增減同時幫忙的工作者總數上限。可由任何執行緒呼叫，不上鎖。
     *
     * <p>例如 tick 執行緒開始執行區域時減一，結束時加一；兩者必須成對，否則上限會一直偏掉。刻意不提供
     * 直接設定的方法，因為多條執行緒各自算好再寫入時，舊值可能蓋掉新值。
     *
     * <p>上限只影響速度：降低時工作者做完手上的小包才停，呼叫者不受限制。
     */
    public void adjustWorkerLimit(int delta) {
        int available = permits.addAndGet(delta);
        if (delta > 0 && available > 0 && registered.get() > 0 && select(0) != null) {
            int allowed = Math.min(delta, available);
            wakeWorkers(allowed, allowed);
        }
    }

    /** 上限還容許幾個工作者加入；負數代表仍有這麼多超額的工作者尚未停下。 */
    int availableWorkers() {
        return permits.get();
    }

    /** 目前大約有幾個工作者可以幫忙同一個區域。 */
    public int availableHelpers() {
        return Math.min(Math.min(permits.get(), workers.length), config.maxWorkersPerRegion());
    }

    /** 預估的總耗時是否達到平行計算的門檻。 */
    public boolean isWorthwhile(WorkKind kind, int count) {
        return kind.estimatedNanosPerItem() * count >= config.minParallelNanos();
    }

    public ParallelStats.Snapshot stats() {
        return stats.snapshot();
    }

    /** 要求工作者在做完手上的小包後結束，這個方法本身不等待。之後的呼叫會依序執行。 */
    public void shutdown() {
        shutdown = true;
        for (Worker worker : workers) {
            LockSupport.unpark(worker);
        }
    }

    /** 等待所有工作者結束；逾時則回傳 {@code false}。 */
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        for (Worker worker : workers) {
            long remaining = Math.max(0, deadline - System.nanoTime());
            TimeUnit.NANOSECONDS.timedJoin(worker, remaining);
            if (worker.isAlive()) {
                return false;
            }
        }
        return true;
    }

    private void runSequential(ParallelRegion.Phase phase, ParallelRegion region, WorkKind kind, int count,
                               IntConsumer task) {
        long start = System.nanoTime();
        boolean completed = false;
        phase.region = region;
        try {
            for (int i = 0; i < count; i++) {
                task.accept(i);
            }
            completed = true;
        } finally {
            phase.region = null;
            long elapsed = System.nanoTime() - start;
            if (completed) {
                kind.record(elapsed, count);
            }
            stats.addSequential(elapsed);
            region.stats.addSequential(elapsed);
        }
    }

    private void runParallel(ParallelRegion.Phase phase, ParallelRegion region, WorkKind kind, int count,
                             IntConsumer task, int chunkSize) {
        long start = System.nanoTime();
        long computeStart = start;
        long waitStart = start;
        Batch batch = new Batch(region, task, count, chunkSize);
        int slot = -1;
        try {
            slot = register(batch);
            if (slot >= 0) {
                int available = permits.get();
                int limited = wakeWorkers(Math.min(config.maxWorkersPerRegion(), batch.chunkCount - 1), available);
                // 名額在喚醒期間變多，代表剛才只是別的工作者還沒交還，不是受上限所限。
                if (limited > 0 && permits.get() <= available) {
                    batch.limitedHelps.getAndAdd(limited);
                }
            }
            computeStart = System.nanoTime();
            phase.region = region;
            for (int chunk = batch.claim(); chunk >= 0; chunk = batch.claim()) {
                batch.runAsOwner(chunk);
            }
        } finally {
            phase.region = null;
            waitStart = System.nanoTime();
            // 不論如何離開，都不能在工作者仍讀取區域狀態時離開。
            batch.cancelUnclaimed();
            if (slot >= 0) {
                slots.set(slot, null);
                registered.getAndDecrement();
            }
            batch.awaitClaimed();
        }
        long end = System.nanoTime();

        long compute = waitStart - computeStart;
        long worker = batch.workerNanos.get();
        int limited = batch.limitedHelps.get();
        stats.addParallel(computeStart - start, compute, end - waitStart, worker, limited);
        region.stats.addParallel(computeStart - start, compute, end - waitStart, worker, limited);
        if (batch.failure != null) {
            throw ParallelPool.<RuntimeException>sneakyThrow(batch.failure);
        }
        kind.record(compute + worker, count);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    private int register(Batch batch) {
        int start = (int) Thread.currentThread().threadId();
        for (int i = 0; i < SLOTS; i++) {
            int slot = (start + i) & (SLOTS - 1);
            if (slots.get(slot) == null && slots.compareAndSet(slot, null, batch)) {
                registered.getAndIncrement();
                return slot;
            }
        }
        return -1;
    }

    /** 最多喚醒 {@code allowed} 個閒置工作者；回傳想喚醒但超出 {@code allowed} 的閒置工作者數。 */
    private int wakeWorkers(int wanted, int allowed) {
        int limited = 0;
        for (Worker worker : workers) {
            if (wanted <= 0) {
                break;
            }
            if (!worker.idle.get()) {
                continue;
            }
            if (allowed <= 0) {
                limited++;
                wanted--;
            } else if (worker.idle.compareAndSet(true, false)) {
                LockSupport.unpark(worker);
                allowed--;
                wanted--;
            }
        }
        return limited;
    }

    private boolean tryAcquirePermit() {
        int current = permits.get();
        while (current > 0) {
            int witness = permits.compareAndExchange(current, current - 1);
            if (witness == current) {
                return true;
            }
            current = witness;
        }
        return false;
    }

    /** 選出目前工作者最少、還有小包可領的批次；沒有則回傳 {@code null}。 */
    private Batch select(int start) {
        Batch best = null;
        int fewest = config.maxWorkersPerRegion();
        for (int i = 0; i < SLOTS; i++) {
            Batch batch = slots.get((start + i) & (SLOTS - 1));
            if (batch != null && batch.hasUnclaimed()) {
                int helpers = batch.region.helpers.get();
                if (helpers < fewest) {
                    best = batch;
                    fewest = helpers;
                }
            }
        }
        return best;
    }

    private final class Worker extends Thread {

        final AtomicBoolean idle = new AtomicBoolean();
        private int scanStart;

        Worker(int index) {
            super("LightCone Parallel Worker #" + index);
            setDaemon(true);
            scanStart = index;
        }

        @Override
        public void run() {
            ParallelRegion.Phase phase = ParallelRegion.phase();
            while (!shutdown) {
                Batch batch = select(scanStart++);
                if (batch == null) {
                    awaitWork();
                } else if (tryAcquirePermit()) {
                    try {
                        help(batch, phase);
                    } finally {
                        permits.getAndIncrement();
                    }
                } else {
                    batch.limitedHelps.getAndIncrement();
                    awaitWork();
                }
            }
        }

        /** 只做一包就回去重新選擇，因此新來的區域與降低後的上限最多等一個小包就會生效。 */
        private void help(Batch batch, ParallelRegion.Phase phase) {
            if (!batch.region.tryAddHelper(config.maxWorkersPerRegion())) {
                return;
            }
            try {
                int chunk = batch.claim();
                if (chunk >= 0) {
                    batch.runAsWorker(chunk, phase);
                }
            } finally {
                batch.region.helpers.decrementAndGet();
                Thread.interrupted();
            }
        }

        private void awaitWork() {
            // 先標示閒置再檢查一次；提交者與提高上限者則是先更新再看閒置標示，兩邊至少有一方會看到對方。
            idle.set(true);
            if (!shutdown && (permits.get() <= 0 || select(0) == null)) {
                LockSupport.park(ParallelPool.this);
            }
            idle.set(false);
            Thread.interrupted();
        }
    }

    private static final class Batch {

        final ParallelRegion region;
        final int chunkCount;
        final AtomicLong workerNanos = new AtomicLong();
        final AtomicInteger limitedHelps = new AtomicInteger();
        private final IntConsumer task;
        private final int count;
        private final int chunkSize;
        private final Thread owner = Thread.currentThread();
        private final AtomicInteger next = new AtomicInteger();
        private final AtomicInteger unfinished;
        private volatile boolean ownerParked;
        private int failedChunk = Integer.MAX_VALUE;
        private Throwable failure;

        Batch(ParallelRegion region, IntConsumer task, int count, int chunkSize) {
            this.region = region;
            this.task = task;
            this.count = count;
            this.chunkSize = chunkSize;
            this.chunkCount = Math.ceilDiv(count, chunkSize);
            this.unfinished = new AtomicInteger(chunkCount);
        }

        boolean hasUnclaimed() {
            return next.get() < chunkCount;
        }

        int claim() {
            if (!hasUnclaimed()) {
                return -1;
            }
            int chunk = next.getAndIncrement();
            return chunk < chunkCount ? chunk : -1;
        }

        void runAsOwner(int chunk) {
            try {
                runItems(chunk);
            } finally {
                complete(1);
            }
        }

        void runAsWorker(int chunk, ParallelRegion.Phase phase) {
            long start = System.nanoTime();
            phase.region = region;
            try {
                runItems(chunk);
            } finally {
                phase.region = null;
                workerNanos.getAndAdd(System.nanoTime() - start);
                complete(1);
            }
        }

        private void runItems(int chunk) {
            try {
                int from = chunk * chunkSize;
                int to = from + Math.min(chunkSize, count - from);
                for (int i = from; i < to; i++) {
                    task.accept(i);
                }
            } catch (Throwable t) {
                fail(chunk, t);
            }
        }

        /**
         * 小包依索引順序領取，所以失敗時索引更小的小包都已開始，也一定會做到自己的第一個例外為止。
         * 取消其餘小包不會影響「索引最小的例外」是哪一個。
         */
        private void fail(int chunk, Throwable t) {
            synchronized (this) {
                if (chunk < failedChunk) {
                    failedChunk = chunk;
                    failure = t;
                }
            }
            cancelUnclaimed();
        }

        void cancelUnclaimed() {
            int claimed = next.getAndSet(chunkCount);
            if (claimed < chunkCount) {
                complete(chunkCount - claimed);
            }
        }

        private void complete(int chunks) {
            if (unfinished.addAndGet(-chunks) == 0 && ownerParked) {
                LockSupport.unpark(owner);
            }
        }

        void awaitClaimed() {
            long start = System.nanoTime();
            while (unfinished.get() != 0) {
                if (System.nanoTime() - start > SPIN_NANOS) {
                    parkUntilFinished();
                    return;
                }
                Thread.onSpinWait();
            }
        }

        private void parkUntilFinished() {
            boolean interrupted = false;
            ownerParked = true;
            while (unfinished.get() != 0) {
                LockSupport.park(this);
                interrupted |= Thread.interrupted();
            }
            if (interrupted) {
                owner.interrupt();
            }
        }
    }
}
