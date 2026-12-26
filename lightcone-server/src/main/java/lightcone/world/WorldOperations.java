package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import com.mojang.logging.LogUtils;
import lightcone.config.LightConeConfig;
import lightcone.event.CanvasEvents;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginCalls;
import lightcone.plugin.PluginContext;
import lightcone.plugin.PluginTeleports;
import lightcone.plugin.PluginTiers;
import lightcone.plugin.RegionAccess;
import lightcone.plugin.StuckRegionsException;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.TagValueOutput;
import org.bukkit.event.world.WorldSaveEvent;
import org.slf4j.Logger;

/**
 * 伺服器執行中建立與卸載世界。
 *
 * <p>只有持有獨占時才做：其他區域都停住，全域區域也不會走訪世界清單走到一半。獨占保留到目前的工作單位結束，所以
 * 呼叫者可以接著使用新世界。例外是 {@link #leavesOthersRunning}：和 CanvasMC 相同，建立時其他區域照常執行。
 */
public final class WorldOperations {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 關閉世界時會等硬碟，這段期間可能開始關閉伺服器；關閉流程要等它做完，才不會同時存同一個世界。 */
    private static final OperationLock RUNNING = new OperationLock();
    private static final long SHUTDOWN_WAIT_MINUTES = 5L;

    private WorldOperations() {}

    /**
     * Canvas 讓標示支援的外掛建立世界的時機：啟動期間與全域 tick。目前是這種情況時回傳 true。
     */
    private static boolean isNativeTurn() {
        final LightConeConfig config = LightConeConfig.get();
        if (!config.plugins.canvasApi() || !config.worlds.runtimeChanges() || PluginContext.inPluginCode()
            || !TickThread.isTickThread() || TickThread.isShutdownThread()) {
            return false;
        }
        return RegionizedServer.isGlobalTickThread()
            || TickRegionScheduler.getCurrentRegion() == null && TickRegionScheduler.getCurrentTickingTask() == null;
    }

    /**
     * 建立世界時不停住其他區域。世界清單每次都換成新的一份，正在走訪舊清單的區域不受影響；建立與卸載這時都只會在全域執行緒。
     *
     * <p>有排隊執行的外掛時不適用：建立期間會觸發事件，它們的監聽者要等權杖，這時別的外掛可能停住全域執行緒，並使用
     * 建立到一半的世界。
     */
    private static boolean leavesOthersRunning() {
        return !LightConeConfig.get().worlds.stopToCreate() && !PluginTiers.hasQueued() && isNativeTurn();
    }

    /** 呼叫者不能建立世界時丟出例外。要在做任何事之前呼叫。 */
    public static void checkCreator() {
        if (!leavesOthersRunning()) {
            checkCaller("建立世界");
        }
    }

    /** 呼叫者拿不到獨占時丟出例外。要在做任何事之前呼叫。 */
    public static void checkCaller(final String action) {
        if (!LightConeConfig.get().worlds.runtimeChanges()) {
            throw new UnsupportedOperationException("無法" + action + "：lightcone.yml 的 worlds.runtime-changes 已關閉");
        }
        if (PluginContext.inPluginCode()) {
            return;
        }
        if (PluginTiers.isActive() && !TickThread.isTickThread()) {
            throw new IllegalStateException("不可以在非同步執行緒" + action + "，請改用 Bukkit.getScheduler().runTask");
        }
        throw new UnsupportedOperationException("無法" + action + "：需要先停住所有區域，標示支援區域執行緒的外掛沒有這個權利。"
            + "要使用的話，請把外掛名稱加到 lightcone.yml 的 plugins.queued");
    }

    /**
     * 標示支援的外掛沒有停住其他區域的權利，建立世界時由這裡代為取得。
     *
     * <p>等待期間別的外掛可能建立同一個世界，所以要在檢查世界清單之前呼叫。
     *
     * @return 建立完要結束的範圍；不適用、不需要，或呼叫者自己就有權利時是 {@code null}
     * @throws StuckRegionsException 有區域一直停不下來，通常是那裡的外掛正在等這個世界建立
     */
    public static PluginCalls.Scope hold() {
        if (!isNativeTurn() || leavesOthersRunning()) {
            return null;
        }
        try {
            return ExclusiveCommands.enterUnlessStuck();
        } catch (final StuckRegionsException ex) {
            LOGGER.warn("沒有建立世界：{}", ex.getMessage()); // 外掛可能沒有顯示這個例外
            throw ex;
        }
    }

    /** 建立世界，除了 {@link #leavesOthersRunning} 之外都先停住其他區域。期間不屬於任何區域，和啟動時載入世界的環境相同。 */
    public static <T> T create(final Supplier<T> work) {
        if (!leavesOthersRunning()) {
            stopOthers("建立世界");
        }
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (!RUNNING.begin(TickThread.isShutdownThread())) {
            throw new IllegalStateException("伺服器正在關閉，不能建立世界");
        }
        TickRegionScheduler.lightcone$switchRegion(null, null);
        try {
            return work.get();
        } finally {
            RUNNING.end();
            TickRegionScheduler.lightcone$switchRegion(region, worldData);
        }
    }

    private static void stopOthers(final String action) {
        checkCaller(action);
        if (!RegionAccess.claimGlobal()) {
            throw new IllegalStateException("現在不能" + action + "：目前的執行緒持有區塊系統的鎖");
        }
        // 目前就是全域區域時，上面不會停住別人
        RegionAccess.claimShared();
    }

    /** 關閉伺服器時，在停用外掛與存檔之前呼叫。外掛的工作可能比等待區域執行緒的時間還久，之後不再讓它建立或卸載世界。 */
    public static void awaitForShutdown() {
        if (!RUNNING.stop(SHUTDOWN_WAIT_MINUTES, TimeUnit.MINUTES)) {
            LOGGER.error("等不到進行中的世界建立或卸載完成，直接繼續關閉伺服器");
        }
        AsyncUnload.refuseForShutdown();
    }

    /** 關閉伺服器時要存檔的世界。已經關閉的由卸載的一方存檔。 */
    public static List<ServerLevel> worldsForShutdown() {
        final List<ServerLevel> ret = new ArrayList<>();
        for (final ServerLevel world : MinecraftServer.getServer().getAllLevels()) {
            if (world.lightcone$state.isClosed()) {
                LOGGER.warn("世界 {} 還在卸載，由卸載的執行緒存檔", world.getWorld().getName());
            } else {
                ret.add(world);
            }
        }
        return ret;
    }

    /** 關閉伺服器時，其他資料都存檔之後、結束程序之前呼叫：再等一次先前沒等到的卸載。 */
    public static void finishForShutdown() {
        for (final ServerLevel world : MinecraftServer.getServer().getAllLevels()) {
            if (world.lightcone$state.isClosed()) {
                if (!RUNNING.stop(SHUTDOWN_WAIT_MINUTES, TimeUnit.MINUTES)) {
                    LOGGER.error("世界 {} 卸載到一半就結束，最後的改動可能沒有存檔", world.getWorld().getName());
                }
                return;
            }
        }
    }

    // ───── 卸載 ─────

    /**
     * 停住其他區域並確認可以卸載。
     *
     * @return 世界內有玩家，或有玩家、實體正要前往又不能先放好時回傳 false；關閉伺服器並已經開始存檔時也是
     */
    public static boolean beginUnload(final ServerLevel world) {
        stopOthers("卸載世界");
        if (!begin(world)) {
            return false;
        }
        try {
            finishTeleports(world);
            return !isOccupied(world);
        } finally {
            RUNNING.end();
        }
    }

    private static boolean begin(final ServerLevel world) {
        final boolean ret = RUNNING.begin(TickThread.isShutdownThread());
        if (!ret) {
            LOGGER.warn("伺服器正在關閉，不卸載世界 {}，由關閉流程存檔", world.getWorld().getName());
        }
        return ret;
    }

    /** 單一主執行緒的伺服器沒有「途中」，所以先放到目的地，再看裡面有沒有玩家。離開這個世界的也要，否則關閉伺服器時沒有地方放回。 */
    private static void finishTeleports(final ServerLevel world) {
        for (final ServerLevel holder : MinecraftServer.getServer().getAllLevels()) {
            for (final ServerLevel.PendingTeleport teleport : holder.lightcone$pendingTeleports()) {
                final Entity root = teleport.rootVehicle().root;
                if (holder == world || root.level() == world) {
                    PluginTeleports.arrive(root);
                }
            }
        }
    }

    /**
     * 存檔、停掉所有區域並關閉檔案。
     *
     * <p>可以從這個世界自己的區域呼叫。外掛這次操作剩下的步驟仍會做完，和單一主執行緒的伺服器一樣只留在記憶體，不會存檔；
     * 之後由 {@link WorldUnloadedException} 結束這個區域的 tick。
     *
     * @param quiet 監聽這些 Canvas 事件組的外掛已經知道了，不再收到 {@code WorldSaveEvent}；{@link CanvasEvents#EVERYONE} 代表都要通知
     * @param remove 從世界清單移除
     * @return 事件處理函式又讓玩家進入這個世界，或關閉伺服器並已經開始存檔時回傳 false，世界維持原狀
     */
    public static boolean unload(final ServerLevel world, final boolean save, final int quiet, final Runnable remove) {
        if (save && !world.lightcone$state.isClosed()) {
            CanvasEvents.call(new WorldSaveEvent(world.getWorld()), quiet);
        }
        if (world.lightcone$state.isClosed()) {
            return true; // 事件處理函式已經卸載了
        }
        if (!begin(world)) {
            return false;
        }
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();
        try {
            finishTeleports(world);
            // 從這裡開始不再執行外掛程式碼
            if (world.lightcone$state.isClosed()) {
                return true; // 等待期間或抵達的事件裡已經卸載了
            }
            takeRegions(world);
            if (isOccupied(world)) {
                LOGGER.warn("WorldUnloadEvent 或 WorldSaveEvent 期間有玩家或實體前往世界 {}，取消卸載", world.getWorld().getName());
                return false;
            }
            if (!RUNNING.commit(TickThread.isShutdownThread(), () -> stopRegions(world))) {
                LOGGER.warn("伺服器正在關閉，不卸載世界 {}，由關閉流程存檔", world.getWorld().getName());
                return false;
            }
            write(world, save);
            remove.run();
            RegionizedServer.getInstance().lightcone$removeWorld(world);
        } finally {
            RUNNING.end();
            if (region != null && region.regioniser.world == world) {
                TickRegionScheduler.lightcone$switchRegion(homeRegion(), null);
            } else {
                TickRegionScheduler.lightcone$switchRegion(region, worldData);
            }
        }
        world.lightcone$state.gone();
        return true;
    }

    /**
     * 先取得每個區域，拿不到時在這裡丟例外，世界維持原狀。取得時可能要讓卡在鎖上的執行緒先前進，它會產生新的區域，所以
     * 重複到沒有新的為止。
     */
    private static void takeRegions(final ServerLevel world) {
        final ReferenceOpenHashSet<ThreadedRegion<TickRegionData, TickRegionSectionData>> done = new ReferenceOpenHashSet<>();
        boolean found;
        do {
            found = false;
            for (final ThreadedRegion<TickRegionData, TickRegionSectionData> region : regionsOf(world)) {
                if (done.add(region)) {
                    found = true;
                    enter(world, region);
                }
            }
        } while (found);
    }

    /** 之後產生或恢復的區域都不會再排程，見 {@link TickRegions#onRegionActive}。 */
    private static void stopRegions(final ServerLevel world) {
        world.lightcone$state.close();
        for (final ThreadedRegion<TickRegionData, TickRegionSectionData> region : regionsOf(world)) {
            TickRegions.getScheduler().descheduleRegion(region.getData().getRegionSchedulingHandle());
        }
    }

    private static void write(final ServerLevel world, final boolean save) {
        final ChunkHolderManager chunks = world.moonrise$getChunkTaskScheduler().chunkHolderManager;
        attempt(world, () -> chunks.close(false, true, true, false, false)); // 停止載入與生成
        if (save) {
            attempt(world, () -> placeArrivals(world));
            TickRegionScheduler.lightcone$switchRegion(null, null);
            attempt(world, () -> world.saveLevelData(false)); // 和區塊同時寫入，關閉時才等它完成
            attempt(world, () -> chunks.saveUnownedHoldersForShutdown(false));
            for (final ThreadedRegion<TickRegionData, TickRegionSectionData> region : regionsOf(world)) {
                attempt(world, () -> {
                    if (enter(world, region)) {
                        world.transits.finishForShutdown(world);
                        chunks.close(true, true, false, false, false);
                    } else if (!region.getOwnedSections().isEmpty()) {
                        LOGGER.error("無法取得世界 {} 的區域 {}，裡面最後的改動沒有存檔", world.getWorld().getName(), region);
                    }
                });
            }
            attempt(world, world.transits::checkEmptyForShutdown);
        }
        attempt(world, () -> world.getChunkSource().getDataStorage().close());
        attempt(world, () -> chunks.close(false, true, false, true, false)); // 等寫入完成並關閉檔案
    }

    private interface Step {
        void run() throws IOException;
    }

    /** 已經不能回頭，一步失敗時其他步驟仍要做完。 */
    private static void attempt(final ServerLevel world, final Step step) {
        try {
            step.run();
        } catch (final Exception ex) {
            LOGGER.error("Failed to unload world '{}' cleanly", world.getWorld().getName(), ex);
        }
    }

    /** 目的地區塊還沒載入完的實體先放進區塊，才會一起存檔。正要離開的實體不用處理，它會照常抵達別的世界。 */
    private static void placeArrivals(final ServerLevel world) {
        final List<ServerLevel.PendingTeleport> arrivals = arrivals(world, world);
        arrivals.removeIf(teleport -> !world.removePendingTeleport(teleport));
        placeEach(arrivals, teleport -> {
            if (!RegionAccess.claim(world, CoordinateUtils.getChunkX(teleport.to()), CoordinateUtils.getChunkZ(teleport.to()))) {
                throw new IllegalStateException("無法取得目的地的區域：" + teleport.to());
            }
            teleport.rootVehicle().lightcone$arrive();
            for (final Entity.EntityTreeNode node : teleport.rootVehicle().getFullTree()) {
                world.moonrise$getEntityLookup().addEntityForShutdownTeleportComplete(node.root); // 重試時已經放好的不會重複
            }
            teleport.rootVehicle().restore();
            PluginTeleports.arrived(teleport.rootVehicle().getFullTree());
        }, WorldOperations::logLost);
    }

    /** 逐一放置，失敗的在其他都放好之後再試一次，仍失敗就交給 {@code lost}。 */
    static <T> void placeEach(final List<T> arrivals, final Consumer<T> place, final Consumer<T> lost) {
        final List<T> failed = new ArrayList<>();
        for (final T next : arrivals) {
            if (!tryPlace(next, place)) {
                failed.add(next);
            }
        }
        for (final T next : failed) {
            if (!tryPlace(next, place)) {
                lost.accept(next);
            }
        }
    }

    private static <T> boolean tryPlace(final T next, final Consumer<T> place) {
        try {
            place.accept(next);
            return true;
        } catch (final Exception ex) {
            LOGGER.error("Failed to place an arriving entity in a world being unloaded", ex);
            return false;
        }
    }

    /** 印出內容，之後可以用 /summon 補回。 */
    private static void logLost(final ServerLevel.PendingTeleport teleport) {
        for (final Entity.EntityTreeNode node : teleport.rootVehicle().getFullTree()) {
            String data;
            try {
                final TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, node.root.registryAccess());
                node.root.saveWithoutId(output);
                data = output.buildResult().toString();
            } catch (final Exception ex) {
                data = "無法讀取：" + ex;
            }
            LOGGER.error("傳送中的實體可能沒有存檔：{} 前往 {}，內容 {}", node.root.getType(), teleport.to(), data);
        }
    }

    /** 記在 {@code holder}、正要前往 {@code destination} 的傳送。 */
    private static List<ServerLevel.PendingTeleport> arrivals(final ServerLevel holder, final ServerLevel destination) {
        final List<ServerLevel.PendingTeleport> ret = new ArrayList<>(holder.lightcone$pendingTeleports());
        ret.removeIf(teleport -> teleport.rootVehicle().root.level() != destination);
        return ret;
    }

    static boolean isOccupied(final ServerLevel world) {
        if (!world.players().isEmpty() || world.lightcone$state.hasArriving()) {
            return true;
        }
        for (final ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            // 正在看終界片尾、乘坐跨區移動的載具，或對外掛來說已經傳到這裡的玩家，都不在世界的玩家清單
            final PluginTeleports.Deferred deferred = player.lightcone$deferred;
            if (player.level() == world || deferred != null && deferred.world() == world) {
                return true;
            }
        }
        for (final ServerLevel origin : MinecraftServer.getServer().getAllLevels()) {
            // 傳送門還在找出口的實體記在出發的世界。出口找不到了就不會抵達，所以不是玩家也要等
            if (origin != world && !arrivals(origin, world).isEmpty()) {
                return true;
            }
        }
        for (final ServerLevel.PendingTeleport teleport : arrivals(world, world)) {
            for (final Entity.EntityTreeNode node : teleport.rootVehicle().getFullTree()) {
                if (node.root instanceof ServerPlayer) {
                    return true;
                }
            }
        }
        return false;
    }

    // ───── 區域 ─────

    private static ThreadedRegion<TickRegionData, TickRegionSectionData> homeRegion() {
        return TickRegionScheduler.getCurrentTickingTask() instanceof final TickRegionScheduler.RegionScheduleHandle handle && handle.region != null
            ? handle.region.region : null;
    }

    private static List<ThreadedRegion<TickRegionData, TickRegionSectionData>> regionsOf(final ServerLevel world) {
        final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> ret = new ArrayList<>();
        world.regioniser.computeForAllRegions(ret::add);
        return ret;
    }

    /** 取得區域並換過去。區域已經消失時回傳 false。 */
    private static boolean enter(final ServerLevel world, final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {
        final LongArrayList sections = region.getOwnedSections();
        if (sections.isEmpty()) {
            return false;
        }
        final int shift = world.regioniser.sectionChunkShift;
        final long section = sections.getLong(0);
        final int chunkX = CoordinateUtils.getChunkX(section) << shift;
        final int chunkZ = CoordinateUtils.getChunkZ(section) << shift;
        if (world.regioniser.getRegionAtSynchronised(chunkX, chunkZ) != region) {
            return false;
        }
        if (!RegionAccess.claim(world, chunkX, chunkZ)) {
            throw new IllegalStateException("無法取得區域：" + region);
        }
        return TickRegionScheduler.getCurrentRegion() == region;
    }
}
