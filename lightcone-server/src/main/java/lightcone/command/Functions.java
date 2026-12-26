package lightcone.command;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import lightcone.config.LightConeConfig;
import lightcone.plugin.CrossRegionConflictException;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginCalls;
import lightcone.plugin.PluginContext;
import lightcone.plugin.RegionAccess;
import lightcone.schedule.NextTick;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerFunctionManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

/** 資料包函式的執行時機。函式可以碰到任何位置，所以只在獨占下執行；沒有函式要執行時不停住其他區域。 */
public final class Functions {

    private static final Logger LOGGER = LogUtils.getLogger();

    private Functions() {}

    /** 資料包可以自己執行函式。管理員輸入的 {@code /function} 不經過這裡。 */
    private static boolean isEnabled() {
        return ExclusiveCommands.isEnabled() && LightConeConfig.get().commands.functions();
    }

    /** 全域區域每 tick 呼叫一次：更新 {@code tick freeze} 的狀態，再執行載入函式與每 tick 執行的函式。 */
    public static void tick(final MinecraftServer server) {
        if (!ExclusiveCommands.isEnabled()) {
            return;
        }
        server.tickRateManager().tick();
        if (!isEnabled()) {
            return;
        }
        final ServerFunctionManager functions = server.getFunctions();
        final PluginCalls.Scope scope;
        try {
            scope = server.tickRateManager().runsNormally() && functions.lightcone$hasWork() ? ExclusiveCommands.enter() : null;
        } catch (final CrossRegionConflictException ex) {
            return; // 下一個 tick 再執行
        }
        try {
            functions.tick();
        } finally {
            PluginCalls.exit(scope);
        }
        RegionAccess.safepoint();
    }

    /** 執行到期的 {@code schedule}，在更新遊戲時間之後呼叫。一次經過好幾個 tick 時，佇列會依到期時間逐一執行。 */
    public static void tickSchedule(final ServerLevel level) {
        final long now = level.serverLevelData.getGameTime();
        if (!isEnabled() || !level.scheduledEvents.lightcone$isDue(now)) {
            return;
        }
        final PluginCalls.Scope scope;
        try {
            scope = ExclusiveCommands.enter();
        } catch (final CrossRegionConflictException ex) {
            return; // 項目還在佇列裡，下一個 tick 會補做
        }
        try {
            level.scheduledEvents.tick(level.getServer(), now);
        } finally {
            PluginCalls.exit(scope);
        }
        RegionAccess.safepoint();
    }

    /** 載入過的資料包裡有進度獎勵或附魔效果會執行函式。只會變成 true；資料包移除後最多是多取得幾次權杖。 */
    private static volatile boolean triggers;

    private static final DeferredRuns DEFERRED = new DeferredRuns();

    /** 載入會執行函式的進度獎勵或附魔效果時呼叫。 */
    public static void markTriggers() {
        triggers = true;
    }

    public static boolean hasTriggers() {
        return triggers && LightConeConfig.get().commands.functions();
    }

    /**
     * 由進度獎勵或附魔效果觸發的函式，呼叫時多半在某個操作中途。已經持有權杖時當場執行；否則不可以在這裡等，
     * 等待期間別的外掛與指令會改掉呼叫者先前讀到的狀態，所以留到這個操作結束後的安全點。
     *
     * @param source 執行函式的實體，可以是 null
     */
    public static void run(final Entity source, final Runnable run) {
        if (!isEnabled()) {
            return;
        }
        if (!PluginContext.inPluginCode() && DEFERRED.isPending()) {
            defer(source, run); // 同一個操作先觸發的還沒執行
            return;
        }
        if (ExclusiveCommands.isHeld()) {
            Commands.lightcone$holdChain();
            run.run();
            return;
        }
        final PluginCalls.Scope scope;
        try {
            scope = ExclusiveCommands.enterHeld();
        } catch (final CrossRegionConflictException ex) {
            defer(source, run);
            return;
        }
        if (scope == null) {
            defer(source, run);
            return;
        }
        Commands.lightcone$holdChain();
        try {
            run.run();
        } finally {
            PluginCalls.exit(scope);
        }
    }

    /** 留到這個操作結束後的安全點，在獨占下執行。 */
    public static void defer(final Entity source, final Runnable run) {
        final Runnable checked = () -> {
            if (!hasLeft(source)) {
                run.run();
            }
        };
        if (TickRegionScheduler.getCurrentRegion() == null) {
            later(checked); // 全域區域與啟動、關閉伺服器期間沒有這種安全點
        } else {
            DEFERRED.add(checked);
        }
    }

    /**
     * 玩家已經離線。離線時會存檔，之後再用指令把物品從他身上搬到世界裡就會多出一份。
     *
     * <p>觸發函式到安全點之間玩家不會離線：離線是另一個操作，只由玩家所在區域的執行緒處理；等待獨占期間玩家就算
     * 被移到別的區域，那個區域也會停在安全點。延後到別的 tick 執行的才可能遇到。
     */
    public static boolean hasLeft(final Entity source) {
        return source instanceof final ServerPlayer player && player.hasDisconnected();
    }

    /**
     * 安全點呼叫：執行剛結束的操作留下的函式。必須在歸還權杖之前。
     *
     * @return 執行過：下一個要處理的對象可能已經被移走
     */
    public static boolean runDeferred() {
        if (!DEFERRED.isPending() || PluginContext.inPluginCode()) {
            return false;
        }
        final PluginCalls.Scope scope;
        try {
            scope = new ExclusiveCommands.Deferred().enter();
        } catch (final CrossRegionConflictException ex) {
            passOn();
            return true; // 停住其他區域的途中可能已經等待過
        }
        try {
            for (Runnable run; (run = DEFERRED.poll()) != null; ) {
                try {
                    run.run();
                } catch (final Exception ex) {
                    LOGGER.error("執行延後的函式或指令時發生錯誤", ex);
                }
            }
        } finally {
            PluginCalls.exit(scope);
        }
        return true;
    }

    /** 把這條執行緒剩下的工作交給全域區域。最後一個安全點之後才留下的，要等它再執行區域才會做，關閉伺服器時會漏掉。 */
    public static void passOn() {
        while (DEFERRED.isPending()) {
            later(DEFERRED.poll());
        }
    }

    private static final LaterRuns LATER = new LaterRuns(Functions::addGlobal, Functions::addNextTick, Functions::exclusive, RegionAccess::isClosing);
    /** 只由全域區域使用；它停止之後由關閉伺服器的執行緒使用。 */
    private static final ExclusiveCommands.Deferred STOP = new ExclusiveCommands.Deferred();

    private static void addGlobal(final Runnable run) {
        RegionizedServer.getInstance().addTask(run);
    }

    private static void addNextTick(final Runnable run) {
        NextTick.global(() -> addGlobal(run));
    }

    /** 由全域區域在獨占下執行；仍然不能停住其他區域時再延後，不會漏掉。 */
    public static void later(final Runnable run) {
        LATER.add(run);
        if (TickThread.isShutdownThread()) {
            finishLater(); // 全域區域已經停止
        }
    }

    /** 關閉伺服器時，所有區域都停止之後、玩家離線之前呼叫。 */
    public static void finishLater() {
        if (!ExclusiveCommands.isEnabled()) {
            return;
        }
        final int left = LATER.finish();
        if (left != 0) {
            LOGGER.error("有區域停不下來，{} 個由進度或附魔觸發的函式沒有執行", left);
        }
    }

    /** @return 不能停住其他區域時是 false，沒有執行 */
    private static boolean exclusive(final Runnable run) {
        final PluginCalls.Scope scope;
        try {
            scope = STOP.enter();
        } catch (final CrossRegionConflictException ex) {
            return false;
        }
        try {
            run.run();
        } finally {
            PluginCalls.exit(scope);
        }
        return true;
    }

    /** 重新載入資料包時，主執行緒負責的步驟。 */
    public static final class ReloadExecutor implements Executor {

        /** 獨占期間呼叫時由呼叫者自己執行，重新載入完成後指令才結束；其他情況是 null，交給全域區域。 */
        private final BlockingQueue<Runnable> own = ExclusiveCommands.isHeld() ? new LinkedBlockingQueue<>() : null;

        @Override
        public void execute(final Runnable run) {
            if (!ExclusiveCommands.isEnabled()) {
                throw new UnsupportedOperationException();
            }
            if (this.own != null) {
                this.own.add(run);
            } else {
                this.global(run);
            }
        }

        /** 關閉伺服器時不補做：伺服器即將關閉，不需要換上新的資料包。 */
        private void global(final Runnable run) {
            addGlobal(() -> {
                if (!exclusive(run) && !RegionAccess.isClosing()) {
                    NextTick.global(() -> this.global(run));
                }
            });
        }

        public void await(final CompletableFuture<?> result) {
            if (this.own == null) {
                return;
            }
            result.whenComplete((value, ex) -> this.own.add(() -> {}));
            while (!result.isDone() || !this.own.isEmpty()) {
                try {
                    this.own.take().run();
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
