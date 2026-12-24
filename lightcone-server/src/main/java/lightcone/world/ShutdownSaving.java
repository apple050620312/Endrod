package lightcone.world;

import ca.spottedleaf.moonrise.common.util.MoonriseCommon;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import lightcone.config.LightConeConfig;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;

/**
 * 關閉伺服器時加快區塊存檔。寫進檔案的內容和順序都不變，只改變兩件事：
 *
 * <ul>
 *   <li>區域已經全部停止，空出來的核心都用來壓縮區塊。
 *   <li>等硬碟確實寫入（fsync）原本一次等一個檔案，玩家越分散檔案越多。改成先寫完全部的檔案，再同時等。
 * </ul>
 *
 * <p>程序在中途被強制結束時，已經寫入的檔案由作業系統保管，不會因為還沒等硬碟而遺失。所有檔案都等到之後，關閉流程才會繼續。
 */
public final class ShutdownSaving {

    private static final int SYNC_THREADS = 32; // 只是在等硬碟，不占用核心
    private static final int IO_THREADS = 8;
    private static final int BASE_PENDING = 100;
    private static final int PENDING_PER_WORKER = 16;

    private static volatile boolean active;
    private static volatile int pending = BASE_PENDING;

    /** 寫入期間為了讓出位置而關閉、還沒有等硬碟寫入的檔案。 */
    private static final Set<Path> unsynced = ConcurrentHashMap.newKeySet();

    private ShutdownSaving() {}

    /** 所有區域與區塊載入都已經停止，開始存檔之前呼叫。 */
    public static void begin() {
        if (!LightConeConfig.get().saving.fastShutdown()) {
            return;
        }
        final int processors = Runtime.getRuntime().availableProcessors();
        final int workers = Math.max(MoonriseCommon.WORKER_POOL.getCoreThreads().length, processors);
        MoonriseCommon.WORKER_POOL.adjustThreadCount(workers);
        MoonriseCommon.IO_POOL.adjustThreadCount(Math.max(MoonriseCommon.IO_POOL.getCoreThreads().length, Math.min(IO_THREADS, processors)));
        pending = pendingFor(workers);
        active = true;
    }

    /** 測試用。正式環境開始之後就會結束程序，不必還原。 */
    static void reset() {
        active = false;
        pending = BASE_PENDING;
        unsynced.clear();
    }

    static Set<Path> unsynced() {
        return Set.copyOf(unsynced);
    }

    public static boolean active() {
        return active;
    }

    /** 等待寫入的工作最多留幾件。太少的話核心會閒著，太多會占用記憶體。 */
    public static int pending() {
        return active ? pending : BASE_PENDING;
    }

    static int pendingFor(final int workers) {
        return Math.clamp((long)workers * PENDING_PER_WORKER, BASE_PENDING, 1000);
    }

    /** 開著的檔案太多，要先關閉一個。 */
    public static void evict(final RegionFile file) throws IOException {
        if (!active) {
            file.close();
            return;
        }
        try {
            file.lightcone$close(false);
        } finally {
            unsynced.add(file.getPath()); // 內容全部寫出之後才登記，等硬碟寫入時才不會漏掉後半段
        }
    }

    /** 關閉一個世界的全部區域檔，並等硬碟寫入所有內容。每個檔案的失敗互不影響，全部做完才回報。 */
    public static void close(final List<RegionFileStorage> storages) throws IOException {
        final List<Callable<Void>> tasks = new ArrayList<>();
        for (final RegionFileStorage storage : storages) {
            for (final RegionFile file : storage.lightcone$openFiles()) {
                unsynced.remove(file.getPath()); // 寫入期間又打開過，關閉時會一起等
                tasks.add(step(file.getPath(), file::close));
            }
        }
        for (final Path path : List.copyOf(unsynced)) {
            unsynced.remove(path);
            tasks.add(step(path, () -> sync(path)));
        }
        runAll(tasks, SYNC_THREADS);
    }

    @FunctionalInterface
    private interface Step {
        void run() throws IOException;
    }

    /** 失敗時寫出是哪一個檔案。 */
    private static Callable<Void> step(final Path path, final Step step) {
        return () -> {
            try {
                step.run();
            } catch (final IOException ex) {
                throw new IOException("Failed to finish writing " + path, ex);
            }
            return null;
        };
    }

    /** 等的是整個檔案，不限於這次打開之後寫入的內容。 */
    private static void sync(final Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    static void runAll(final List<Callable<Void>> tasks, final int threads) throws IOException {
        if (tasks.isEmpty()) {
            return;
        }
        final AtomicInteger id = new AtomicInteger();
        IOException failure = null;
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.min(threads, tasks.size()), task -> {
            final Thread thread = new Thread(task, "LightCone shutdown save #" + id.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        })) {
            final List<Future<Void>> results = new ArrayList<>(tasks.size());
            for (final Callable<Void> task : tasks) {
                results.add(executor.submit(task));
            }
            for (final Future<Void> result : results) {
                try {
                    await(result);
                } catch (final ExecutionException ex) {
                    if (failure == null) {
                        failure = new IOException("Failed to finish writing region files");
                    }
                    failure.addSuppressed(ex.getCause());
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** 關閉伺服器的執行緒被中斷也要等完，否則檔案可能還沒有寫入。 */
    private static void await(final Future<Void> result) throws ExecutionException {
        boolean interrupted = false;
        while (true) {
            try {
                result.get();
                break;
            } catch (final InterruptedException ex) {
                interrupted = true;
            } catch (final ExecutionException ex) {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw ex;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
