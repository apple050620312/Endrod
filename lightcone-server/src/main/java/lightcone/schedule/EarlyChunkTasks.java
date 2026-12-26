package lightcone.schedule;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;

/**
 * 在兩個 tick 之間執行區域的區塊工作。
 *
 * <p>預設的排程器收到新工作時不會提早執行區域，載入一個區塊要經過三次區域工作，也就是三個 tick。外掛在背景一個接一個載入時，
 * 每個都要 150 毫秒；Paper 的主執行緒在 tick 之間就會處理。平常只在有外掛等區塊時才用到，沒有執行緒；開啟
 * {@code regions.tasks-between-ticks} 時，玩家的操作與區域的其他工作也在這裡執行。
 */
public final class EarlyChunkTasks {

    /** 等待卸載的 section 超過這麼多時，載入改回跟著 tick 進行。 */
    public static final int MAX_UNLOADING_SECTIONS = 2048;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Runnable STOP = () -> {};

    private final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private final List<Thread> threads = new ArrayList<>();
    private final ThreadFactory factory;
    private final int count;
    private volatile boolean started;
    private volatile boolean halted;

    /** @param factory 必須建立能執行區域的執行緒 */
    public EarlyChunkTasks(final int tickThreads, final ThreadFactory factory) {
        this.count = threadCount(tickThreads);
        this.factory = factory;
    }

    static int threadCount(final int tickThreads) {
        return Math.clamp(tickThreads / 4, 1, 4);
    }

    /** 可以在持有區塊系統的鎖時呼叫。 */
    public void submit(final Runnable work) {
        if (this.halted) {
            return;
        }
        this.queue.add(work);
        if (!this.started) {
            this.start();
        }
    }

    private synchronized void start() {
        if (this.started || this.halted) {
            return;
        }
        for (int i = 0; i < this.count; ++i) {
            final Thread thread = this.factory.newThread(this::run);
            thread.setName("Folia Region Chunk Task Thread #" + i);
            this.threads.add(thread);
            thread.start();
        }
        this.started = true;
    }

    private void run() {
        while (!this.halted) {
            final Runnable work;
            try {
                work = this.queue.take();
            } catch (final InterruptedException _) {
                continue; // 外掛可能中斷它，只有 halt 才會停止
            }
            if (this.halted) {
                break;
            }
            try {
                work.run();
            } catch (final Throwable throwable) {
                LOGGER.error("Failed to run chunk tasks between ticks", throwable);
            }
        }
        this.queue.add(STOP); // 叫醒下一條
    }

    /** 做完手上的就停，不等待。 */
    public synchronized void halt() {
        this.halted = true;
        this.queue.add(STOP);
    }

    /** @param millis 0 代表一直等 */
    public boolean join(final long millis) {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        boolean interrupted = false;
        try {
            for (final Thread thread : this.threads()) {
                while (thread.isAlive()) {
                    final long left = millis == 0L ? 0L : TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (millis != 0L && left <= 0L) {
                        return false;
                    }
                    try {
                        thread.join(left);
                    } catch (final InterruptedException _) {
                        interrupted = true;
                    }
                }
            }
            return true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public synchronized List<Thread> threads() {
        return List.copyOf(this.threads);
    }
}
