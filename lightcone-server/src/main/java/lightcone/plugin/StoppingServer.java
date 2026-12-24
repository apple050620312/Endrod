package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 關閉伺服器時停用外掛。外掛由關閉伺服器的執行緒停用，這時所有區域都已經停止，沒有別的執行緒會存取世界，所以和 Paper 的主執行緒一樣
 * 可以存取全部。回答「不是」的話，外掛會改排工作，但停用中的外掛不能排工作，後面的存檔就不會執行。
 *
 * <p>只影響外掛呼叫的 API，核心自己的判斷不變。
 */
public final class StoppingServer {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** 馬上執行的工作裡又要求馬上執行，超過這麼多層就照一般情況拒絕；一直重新排自己的工作才會停下來。 */
    private static final int MAX_NESTED = 16;
    /** 只有關閉伺服器的執行緒會存取。 */
    private static int nested;

    private StoppingServer() {}

    /** 目前是關閉伺服器的執行緒，可以存取所有位置與全域的資料。 */
    public static boolean ownsEverything() {
        return TickThread.isShutdownThread() && LightConeConfig.get().plugins.stoppingAccess();
    }

    /**
     * 停用中的外掛要求下一個 tick 執行的工作：不會再有 tick，直接在這裡做完。有些外掛認為全域執行緒不能存取實體，
     * 就算回答兩者都可以，還是會改用實體的排程器。
     *
     * @return 不是這種情況時是 {@code null}，由呼叫者照一般的方式處理
     */
    public static @Nullable ScheduledTask runNow(final Plugin plugin, final Consumer<ScheduledTask> work) {
        return ownsEverything() && !plugin.isEnabled() ? perform(plugin, work) : null;
    }

    /**
     * 外掛在關閉伺服器時要求的非同步傳送。不會再有 tick 接著做，外掛等結果時關閉流程就會停在那裡，後面的存檔不會執行。單一主執行緒的
     * 伺服器這時也是當場傳送，但目的地要已經載入；這裡會先載入，所以一定有結果。
     *
     * @param teleport 在外掛的程式碼內執行的同步傳送
     * @return 不是這種情況時是 {@code null}，由呼叫者照一般的方式處理
     */
    public static @Nullable CompletableFuture<Boolean> teleportNow(final BooleanSupplier teleport) {
        if (!ownsEverything() || !PluginContext.inPluginCode()) {
            return null;
        }
        try {
            return CompletableFuture.completedFuture(teleport.getAsBoolean());
        } catch (final Exception failure) {
            LOGGER.error("關閉伺服器時傳送失敗", failure);
            return CompletableFuture.failedFuture(failure);
        }
    }

    static @Nullable ScheduledTask perform(final Plugin plugin, final Consumer<ScheduledTask> work) {
        if (nested >= MAX_NESTED) {
            return null;
        }
        final FinishedTask task = new FinishedTask(plugin);
        ++nested;
        try {
            work.accept(task);
        } catch (final Throwable throwable) {
            plugin.getLogger().log(Level.WARNING, "Task for " + plugin.getPluginMeta().getDisplayName() + " generated an exception while the server is stopping", throwable);
        } finally {
            --nested;
            task.state = ScheduledTask.ExecutionState.FINISHED;
        }
        return task;
    }

    private static final class FinishedTask implements ScheduledTask {

        private final Plugin plugin;
        private volatile ExecutionState state = ExecutionState.RUNNING;

        private FinishedTask(final Plugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public Plugin getOwningPlugin() {
            return this.plugin;
        }

        @Override
        public boolean isRepeatingTask() {
            return false;
        }

        @Override
        public CancelledState cancel() {
            return this.state == ExecutionState.RUNNING ? CancelledState.RUNNING : CancelledState.ALREADY_EXECUTED;
        }

        @Override
        public ExecutionState getExecutionState() {
            return this.state;
        }
    }
}
