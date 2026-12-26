package lightcone.world;

import com.mojang.logging.LogUtils;
import io.canvasmc.canvas.WorldUnloadResult;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import lightcone.config.LightConeConfig;
import lightcone.event.CanvasEvents;
import lightcone.plugin.CrossRegionConflictException;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginCalls;
import lightcone.plugin.StuckRegionsException;
import lightcone.schedule.NextTick;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.bukkit.craftbukkit.CraftServer;
import org.slf4j.Logger;

/**
 * 標示支援區域執行緒的外掛卸載世界（Canvas 的 {@code unloadWorldAsync}）。
 *
 * <p>這種外掛沒有停住其他區域的權利，所以由全域 tick 代為取得，和會碰到整個世界的指令相同。結果一律在全域 tick 上回報。
 */
public final class AsyncUnload {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 別的執行緒持有區塊系統的鎖時停不住其他區域，下一個 tick 再試。 */
    private static final int MAX_TRIES = 100;

    /** 已經排定、還沒回報結果的。從這裡移除的人負責回報，所以只會回報一次。 */
    private static final Set<AsyncUnload> PENDING = ConcurrentHashMap.newKeySet();

    private final CraftServer server;
    private final ServerLevel world;
    private final boolean save;
    private final Consumer<WorldUnloadResult> callback;
    private int tries;

    private AsyncUnload(final CraftServer server, final ServerLevel world, final boolean save, final Consumer<WorldUnloadResult> callback) {
        this.server = server;
        this.world = world;
        this.save = save;
        this.callback = callback;
    }

    /** 只能在全域 tick 呼叫。不能卸載的原因會立刻回報，其餘等做完。 */
    public static void request(final CraftServer server, final ServerLevel world, final boolean save, final Consumer<WorldUnloadResult> callback) {
        final AsyncUnload unload = new AsyncUnload(server, world, save, callback);
        if (world.lightcone$state.isClosed() || !world.lightcone$state.startUnloading()) {
            unload.report(WorldUnloadResult.FAIL_ALREADY_UNLOADING);
            return;
        }
        final WorldUnloadResult refused = unload.refusal();
        if (refused != null) {
            unload.finish(refused);
        } else {
            PENDING.add(unload);
            RegionizedServer.getInstance().addTask(unload::run);
        }
    }

    /** 關閉伺服器時，全域 tick 已經結束、外掛還沒停用時呼叫：排定的工作不會再執行，外掛可能在等結果。 */
    static void refuseForShutdown() {
        for (final AsyncUnload unload : PENDING) {
            unload.finishPending(WorldUnloadResult.FAIL_IS_SHUTDOWN);
        }
    }

    private void finishPending(final WorldUnloadResult result) {
        if (PENDING.remove(this)) {
            this.finish(result);
        }
    }

    private String name() {
        return this.world.getWorld().getName();
    }

    /** 檢查的順序和 Canvas 相同。@return 可以卸載時是 {@code null} */
    private WorldUnloadResult refusal() {
        if (this.world.dimension() == Level.OVERWORLD) {
            return WorldUnloadResult.FAIL_IS_OVERWORLD;
        }
        if (MinecraftServer.getServer().hasStopped()) {
            return WorldUnloadResult.FAIL_IS_SHUTDOWN;
        }
        if (this.world.lightcone$state.hasArriving()) {
            return WorldUnloadResult.FAIL_PLAYERS_JOINING;
        }
        for (final ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            if (player.level() == this.world) {
                return WorldUnloadResult.FAIL_PLAYERS_PRESENT;
            }
        }
        // 觸發事件之前先確認做得到，外掛才不會以為世界已經沒有了
        if (!LightConeConfig.get().worlds.runtimeChanges()) {
            LOGGER.warn("沒有卸載世界 {}：worlds.runtime-changes 已關閉", this.name());
            return WorldUnloadResult.FAIL_UNKNOWN;
        }
        if (!ExclusiveCommands.isEnabled()) {
            LOGGER.warn("沒有卸載世界 {}：卸載要先停住所有區域，plugins.allow-unsupported 已關閉，這個功能沒有啟用", this.name());
            return WorldUnloadResult.FAIL_UNKNOWN;
        }
        try {
            return CanvasEvents.refusesUnload(this.world.getWorld()) ? WorldUnloadResult.FAIL_UNLOAD_EVENT : null;
        } catch (final Throwable thrown) {
            LOGGER.error("Failed to prepare unloading world '{}'", this.name(), thrown);
            return WorldUnloadResult.FAIL_UNKNOWN;
        }
    }

    private void run() {
        if (!PENDING.contains(this)) {
            return; // 關閉伺服器時已經回報了
        }
        WorldUnloadResult result = WorldUnloadResult.FAIL_UNKNOWN;
        PluginCalls.Scope scope = null;
        try {
            scope = ExclusiveCommands.enterUnlessStuck();
            result = this.unload();
        } catch (final StuckRegionsException ex) {
            LOGGER.warn("沒有卸載世界 {}：{}", this.name(), ex.getMessage()); // 再試也只會讓整台伺服器再停一次
        } catch (final CrossRegionConflictException ex) {
            if (scope == null && ++this.tries < MAX_TRIES) {
                NextTick.global(() -> RegionizedServer.getInstance().addTask(this::run));
                return;
            }
            LOGGER.warn("沒有卸載世界 {}：現在不能停住其他區域", this.name(), ex);
        } catch (final Throwable thrown) {
            LOGGER.error("Failed to unload world '{}'", this.name(), thrown);
        } finally {
            PluginCalls.exit(scope);
        }
        this.finishPending(result);
    }

    /** 持有獨占時呼叫。 */
    private WorldUnloadResult unload() {
        if (this.world.lightcone$state.isClosed()) {
            return WorldUnloadResult.SUCCESS; // 等待期間別的外掛已經卸載了
        }
        if (WorldOperations.beginUnload(this.world)
            && WorldOperations.unload(this.world, this.save, CanvasEvents.UNLOAD, () -> this.server.lightcone$forget(this.world))) {
            return WorldUnloadResult.SUCCESS;
        }
        if (MinecraftServer.getServer().hasStopped()) {
            return WorldUnloadResult.FAIL_IS_SHUTDOWN;
        }
        return this.world.lightcone$state.hasArriving() ? WorldUnloadResult.FAIL_PLAYERS_JOINING
            : WorldOperations.isOccupied(this.world) ? WorldUnloadResult.FAIL_PLAYERS_PRESENT : WorldUnloadResult.FAIL_UNKNOWN;
    }

    private void finish(final WorldUnloadResult result) {
        this.world.lightcone$state.endUnloading();
        this.report(result);
    }

    /** 外掛的錯誤不可以讓全域 tick 停止。 */
    private void report(final WorldUnloadResult result) {
        try {
            this.callback.accept(result);
        } catch (final Throwable thrown) {
            LOGGER.error("A plugin failed to handle the result {} of unloading world '{}'", result, this.name(), thrown);
        }
    }
}
