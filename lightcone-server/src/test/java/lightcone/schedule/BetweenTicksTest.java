package lightcone.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import lightcone.config.LightConeConfig;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler.SchedulerType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 兩個 tick 之間要不要處理玩家的操作與區域的工作。 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BetweenTicksTest {

    private static final long FIRST_TICK_NANOS = TimeUnit.SECONDS.toNanos(3L);

    @TempDir
    private Path dir;
    private TickRegionScheduler scheduler;

    /** 沒有區塊的區域，和全域區域相同。 */
    private static final class Handle extends TickRegionScheduler.RegionScheduleHandle {

        private final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean ticking = new AtomicBoolean();
        private final AtomicInteger ticks = new AtomicInteger();

        private Handle(final long delayNanos) {
            super(null, System.nanoTime() + delayNanos);
        }

        @Override
        protected boolean tryMarkTicking() {
            return !this.ticking.getAndSet(true);
        }

        @Override
        protected boolean markNotTicking() {
            return this.ticking.getAndSet(false);
        }

        @Override
        protected void tickRegion(final long tickCount, final long startTime, final long scheduledEnd) {
            this.ticks.incrementAndGet();
            this.runRegionTasks(() -> true);
        }

        @Override
        protected void runRegionTasks(final BooleanSupplier canContinue) {
            Runnable task;
            do {
                task = this.tasks.poll();
                if (task != null) {
                    task.run();
                }
            } while (task != null && canContinue.getAsBoolean());
        }

        @Override
        protected boolean hasIntermediateTasks() {
            return !this.tasks.isEmpty();
        }
    }

    private void load(final String value) throws IOException {
        LightConeConfig.load(Files.writeString(this.dir.resolve("lightcone.yml"), "regions:\n  tasks-between-ticks: " + value + "\n"));
    }

    private Handle start(final SchedulerType type, final long delayNanos) {
        this.scheduler = new TickRegionScheduler(type, 1);
        this.scheduler.start();
        final Handle handle = new Handle(delayNanos);
        this.scheduler.scheduleRegion(handle);
        return handle;
    }

    /** @return 工作執行時已經過了幾個 tick */
    private int run(final Handle handle) throws InterruptedException {
        final AtomicInteger ticks = new AtomicInteger(-1);
        final CountDownLatch done = new CountDownLatch(1);
        handle.tasks.add(() -> {
            ticks.set(handle.ticks.get());
            done.countDown();
        });
        this.scheduler.setHasTasks(handle);
        assertTrue(done.await(20L, TimeUnit.SECONDS));
        return ticks.get();
    }

    @AfterEach
    void stop() throws IOException {
        if (this.scheduler != null) {
            assertTrue(this.scheduler.halt(true, TimeUnit.SECONDS.toNanos(20L)));
        }
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void 換過來的伺服器不等下一個tick() throws Exception {
        this.load("auto");
        assertEquals(0, this.run(this.start(SchedulerType.AFFINITY, FIRST_TICK_NANOS)));
    }

    @Test
    void 平常等到下一個tick() throws Exception {
        this.load("auto");
        assertEquals(1, this.run(this.start(SchedulerType.EDF, TimeUnit.MILLISECONDS.toNanos(500L))));
    }

    @Test
    void 兩邊都可以自己決定() throws Exception {
        this.load("true");
        assertEquals(0, this.run(this.start(SchedulerType.EDF, FIRST_TICK_NANOS)));
        this.stop();
        this.load("false");
        assertEquals(1, this.run(this.start(SchedulerType.AFFINITY, TimeUnit.MILLISECONDS.toNanos(500L))));
    }

    /** 工作一直進來時，不可以漏掉任何一件，也不可以和 tick 同時執行或讓 tick 停下來。 */
    @Test
    void 工作不會漏掉也不會和tick同時執行() throws Exception {
        this.load("auto");
        final Handle handle = this.start(SchedulerType.AFFINITY, TimeUnit.MILLISECONDS.toNanos(50L));
        final int count = 4000;
        final CountDownLatch done = new CountDownLatch(count);
        final AtomicBoolean inside = new AtomicBoolean();
        final AtomicBoolean overlapped = new AtomicBoolean();
        final AtomicInteger outsideTicks = new AtomicInteger();
        final AtomicInteger last = new AtomicInteger(-1);
        for (int i = 0; i < count; ++i) {
            final int index = i;
            handle.tasks.add(() -> {
                if (inside.getAndSet(true) || last.getAndSet(index) != index - 1) {
                    overlapped.set(true);
                }
                if (Thread.currentThread().getName().contains("Task")) {
                    outsideTicks.incrementAndGet();
                }
                inside.set(false);
                done.countDown();
            });
            this.scheduler.setHasTasks(handle);
            if (i % 8 == 0) {
                Thread.sleep(0L, 200_000);
            }
        }
        assertTrue(done.await(20L, TimeUnit.SECONDS), () -> "漏掉 " + done.getCount() + " 件");
        assertFalse(overlapped.get(), "同時執行或順序不對");
        assertTrue(handle.ticks.get() > 5, () -> "tick 停下來了：" + handle.ticks.get());
        assertTrue(outsideTicks.get() > count / 2, () -> "只有 " + outsideTicks.get() + " 件在兩個 tick 之間執行");
    }
}
