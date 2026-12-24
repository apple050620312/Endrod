package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.util.ServerStopRejectedExecutionException;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.slf4j.Logger;

/**
 * 「排到主執行緒執行」的工作。沒有主執行緒，改由全域 tick 依提交順序逐一執行；外掛提交的工作執行前先停住其他區域。
 *
 * <p>來源是外掛直接呼叫 {@code MinecraftServer} 的排程方法或 {@code processQueue}。
 */
public final class MainTasks {

    private static final Logger LOGGER = LogUtils.getLogger();

    private enum Phase {
        /** 由全域 tick 執行。 */
        OPEN,
        /** 關閉伺服器時，區域可能還在執行。先留著，等所有區域停止後才補做。 */
        CLOSING,
        /** 已經補做完，之後提交的立刻在提交的執行緒上執行，和停止後的伺服器相同。 */
        FINISHED
    }

    private static final Submissions QUEUE = new Submissions();
    /** 目前執行緒是否正在執行這裡的工作；這時再交付的工作要排隊，和原本的事件迴圈相同。 */
    private static final ThreadLocal<Boolean> RUNNING = new ThreadLocal<>();
    private static volatile Phase phase = Phase.OPEN;
    /** 正在補做的執行緒。它執行的工作再提交的不補做，否則每 tick 重複提交自己的工作會讓伺服器關不掉。 */
    private static volatile Thread finisher;

    private MainTasks() {}

    // ───── 佇列 ─────

    /** 給 {@code MinecraftServer.processQueue}：外掛會直接對它呼叫 {@code add}。 */
    public static Queue<Runnable> queue() {
        return QUEUE;
    }

    /** 提交時就要記住是哪個外掛，執行時已經查不出來。 */
    private static final class Submissions extends ConcurrentLinkedQueue<Runnable> {

        @Override
        public boolean add(final Runnable run) {
            return this.offer(run);
        }

        @Override
        public boolean offer(final Runnable run) {
            return super.offer(new Submitted(run, owner(run), false));
        }

        @Override
        public boolean addAll(final Collection<? extends Runnable> tasks) {
            for (final Runnable task : tasks) {
                this.offer(task);
            }
            return !tasks.isEmpty();
        }

        /** 透過 {@code execute} 交付的工作，關閉伺服器時還沒執行的要補做。 */
        private void execute(final Runnable run) {
            final boolean required = Thread.currentThread() != finisher;
            final Submitted submitted = new Submitted(run, owner(run), required);
            super.offer(submitted);
            // 剛好在補做完之後才放進來的話，不會再有人執行；移得掉就代表還沒有人拿走
            if (required && phase == Phase.FINISHED && this.remove(submitted)) {
                runTask(submitted);
            }
        }

        /** @return 不需要排隊時是 null */
        private static String owner(final Runnable run) {
            if (!PluginTiers.hasQueued()) {
                // 標示支援的外掛排的同步工作會停住其他區域，它再交出來的工作也要一樣
                return PluginTiers.mayReachOthers() && PluginContext.inPluginCode() ? PluginContext.current().plugin : null;
            }
            PluginMeta owner = PluginTiers.ownerOf(run.getClass());
            if (owner == null) {
                owner = PluginTiers.caller();
            }
            if (owner == null) {
                // 從外掛自己的執行緒池提交時堆疊上可能沒有外掛的類別，寧可多排一次隊
                return "MinecraftServer";
            }
            return PluginTiers.isQueued(owner) ? owner.getName() : null;
        }
    }

    /** 用物件本身識別，不可以改成 record：同一個工作可能提交兩次。 */
    private static final class Submitted implements Runnable {
        private final Runnable task;
        private final String owner;
        private final boolean required;

        private Submitted(final Runnable task, final String owner, final boolean required) {
            this.task = task;
            this.owner = owner;
            this.required = required;
        }

        @Override
        public void run() {
            this.task.run();
        }
    }

    /**
     * 全域 tick 每次呼叫一次，只能在工作單位之間：每個工作都先停住其他區域才開始，所以看不到做到一半的操作。
     * 執行途中新增的工作留到下一次，避免重複提交自己的工作卡住整個 tick。
     */
    public static void tick() {
        if (QUEUE.isEmpty()) {
            return;
        }
        for (int left = QUEUE.size(); left > 0 && phase == Phase.OPEN; --left) {
            final Runnable task = QUEUE.poll();
            if (task == null) {
                return;
            }
            RegionAccess.safepoint();
            runQueued(task);
        }
        RegionAccess.safepoint();
    }

    // ───── 每 tick 執行的工作 ─────

    private static final List<Submitted> TICKABLES = new CopyOnWriteArrayList<>();

    /**
     * {@code MinecraftServer.addTickable}。沒有主執行緒的伺服器不執行這些工作，只替排隊的外掛補上。
     *
     * @return 是否接手
     */
    public static boolean addTickable(final Runnable tickable) {
        final PluginMeta owner = PluginCallbacks.queuedOwner(tickable);
        return owner != null && TICKABLES.add(new Submitted(tickable, owner.getName(), false));
    }

    /** 全域 tick 每次呼叫一次，只能在工作單位之間。其中一個丟出 {@link Exception} 時只記錄，後面的照常執行。 */
    public static void tickTickables() {
        for (final Submitted tickable : TICKABLES) {
            RegionAccess.safepoint();
            runQueued(tickable);
        }
        RegionAccess.safepoint();
    }

    /** 關閉伺服器時在所有區域停止之後、外掛停用之前呼叫。 */
    public static void finish() {
        finisher = Thread.currentThread();
        try {
            drainRequired();
            phase = Phase.FINISHED;
            drainRequired();
        } finally {
            finisher = null;
        }
    }

    private static void drainRequired() {
        for (Runnable task = QUEUE.poll(); task != null; task = QUEUE.poll()) {
            if (task instanceof Submitted submitted && submitted.required) {
                runQueued(task);
            }
        }
    }

    private static void runQueued(final Runnable task) {
        final PluginCalls.Scope scope = task instanceof Submitted submitted && submitted.owner != null
            ? PluginCalls.begin(submitted.owner, true) : null;
        try {
            runTask(task);
        } finally {
            PluginCalls.exit(scope);
        }
    }

    private static void runTask(final Runnable task) {
        final Boolean outer = RUNNING.get();
        RUNNING.set(Boolean.TRUE);
        try {
            task.run();
        } catch (final Exception exception) {
            LOGGER.error("執行主執行緒工作時發生錯誤", exception);
        } finally {
            if (outer == null) {
                RUNNING.remove();
            }
        }
    }

    // ───── MinecraftServer 的排程方法 ─────

    /** 沒有排隊的外掛時維持原本的行為（丟出例外）。 */
    public static boolean isAvailable() {
        return PluginTiers.hasQueued() || PluginTiers.mayReachOthers() && PluginContext.inPluginCode(); // 後者是標示支援的外掛排的同步工作
    }

    /** 排隊的外掛在區域執行緒上時，對它來說就是主執行緒。 */
    private static boolean runsNow() {
        return phase == Phase.FINISHED ? Thread.currentThread() != finisher : RUNNING.get() == null && PluginContext.inPluginCode();
    }

    public static void execute(final Runnable task) {
        if (runsNow()) {
            runTask(task);
        } else {
            QUEUE.execute(task);
        }
    }

    /** 和 {@link #execute} 相同，但一定排隊。 */
    public static void schedule(final Runnable task) {
        QUEUE.execute(task);
    }

    public static void executeIfPossible(final Runnable task) {
        if (phase != Phase.OPEN) {
            throw new ServerStopRejectedExecutionException("Server already shutting down");
        }
        execute(task);
    }

    public static <V> CompletableFuture<V> submit(final Supplier<V> task) {
        return runsNow() ? CompletableFuture.completedFuture(task.get()) : CompletableFuture.supplyAsync(task, QUEUE::execute);
    }

    public static void executeBlocking(final Runnable task) {
        if (runsNow() || PluginContext.inPluginCode()) {
            task.run();
            return;
        }
        if (TickThread.isTickThread()) {
            // 工作要停住這個區域才能開始，等下去就是互相等待
            throw new UnsupportedOperationException("不能在區域執行緒上等待全域 tick");
        }
        submit(() -> {
            task.run();
            return null;
        }).join();
    }

    /** 關閉伺服器，在等待區域執行緒結束之前呼叫。之後不再由全域 tick 執行，改由 {@link #finish()} 補做必要的工作。 */
    public static void close() {
        phase = Phase.CLOSING;
    }
}
