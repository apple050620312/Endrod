package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import lightcone.config.LightConeConfig;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginContext;
import lightcone.schedule.SyncCalls;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;
import org.slf4j.Logger;

/**
 * 伺服器執行中儲存全部資料。玩家與區塊由各自的區域儲存，其餘在全域執行緒儲存。
 *
 * <p>呼叫的執行緒會等到全部完成，所以不可以從任何區域或全域執行緒呼叫。
 */
public final class FullSave {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long PLAYER_LIMIT_MILLIS = 10_000L;

    /** 執行 {@code /save-all}。一次做一個，先下的先做；關閉伺服器時不必等它。 */
    private static final ThreadPoolExecutor COMMANDS = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
        Thread.ofPlatform().daemon().name("LightCone Save-All").factory());

    static {
        COMMANDS.allowCoreThreadTimeOut(true);
    }

    private FullSave() {}

    /** {@code /save-all} 是否由各區域自己存檔。外掛代為執行時會以為回傳就是存完了，所以停住所有區域，當場存完。 */
    public static boolean isByRegion() {
        return LightConeConfig.get().saving.saveAllByRegion() && !PluginContext.inPluginCode();
    }

    /**
     * 執行 {@code /save-all}：各區域在自己的 tick 存檔，全部存完才回報結果。
     *
     * @return false 代表所有區域都已經停住，由呼叫者當場存完
     */
    public static boolean start(final CommandSourceStack source, final boolean flush) {
        if (ExclusiveCommands.isHeld()) {
            return false;
        }
        final CompletableFuture<Void> saving = CompletableFuture.runAsync(() -> {
            boolean saved = false;
            try {
                saved = run(source.getServer(), true, flush, true);
            } catch (final RuntimeException ex) {
                LOGGER.error("執行 /save-all 時發生錯誤", ex);
            }
            report(source, saved);
        }, COMMANDS);
        if (source.source instanceof final RconConsoleSource rcon) {
            rcon.lightcone$saving = saving;
        }
        return true;
    }

    private static void report(final CommandSourceStack source, final boolean saved) {
        final Runnable message = () -> {
            if (saved) {
                source.sendSuccess(() -> Component.translatable("commands.save.success"), true);
            } else {
                source.sendFailure(Component.translatable("commands.save.failed"));
            }
        };
        if (source.getEntity() instanceof final ServerPlayer player) {
            SyncCalls.call(player, message);
        } else {
            SyncCalls.call(message);
        }
    }

    /** 等這個 RCON 連線剛才要求的存檔做完。備份工具把收到回覆當成已經存完。 */
    public static void await(final RconConsoleSource source) {
        final CompletableFuture<?> saving = source.lightcone$saving;
        if (saving != null) {
            source.lightcone$saving = null;
            saving.join();
        }
    }

    /** @return 有玩家沒存到，或關閉伺服器時沒有做完時是 false。關閉伺服器時剩下的由關閉流程儲存 */
    public static boolean run(final MinecraftServer server, final boolean silent, final boolean flush, final boolean force) {
        // 和原版一樣先通知外掛：它們在事件裡寫進實體與區塊的資料，這次要一起存到
        final boolean open = SyncCalls.call(() -> {
            server.notificationManager().serverSaveStarted();
            SharedDataSaver.notifyPlugins(server.getAllLevels(), force);
        });
        if (!open) {
            return false;
        }
        try {
            return saveAll(server, silent, flush, force);
        } finally {
            server.notificationManager().serverSaveCompleted();
        }
    }

    private static boolean saveAll(final MinecraftServer server, final boolean silent, final boolean flush, final boolean force) {
        final List<World> worlds = new ArrayList<>();
        for (final ServerLevel level : server.getAllLevels()) {
            worlds.add(new World(server, level, force || !level.noSave));
        }
        // 留下大部分的執行緒，其他區域才不會一起停住
        final int parallel = Math.max(1, TickRegions.getScheduler().getTotalThreadCount() / 4);
        final List<ServerPlayer> missed = new SaveSteps<>(new Players(server, System.nanoTime()), SyncCalls::isClosed, parallel, PLAYER_LIMIT_MILLIS).run(worlds);
        if (missed == null) {
            return false;
        }
        for (final ServerPlayer player : missed) {
            LOGGER.warn("沒有等到 {} 進入任何區域，這次沒有儲存他的資料", player.getScoreboardName());
        }
        final boolean[] result = new boolean[1];
        if (!SyncCalls.call(() -> result[0] = saveShared(server, silent, force))) {
            return false;
        }
        for (final ServerLevel level : server.getAllLevels()) {
            if (!awaitRegions(level.lightcone$state.encoding())) { // 突襲與龍戰
                return false;
            }
        }
        if (flush) {
            awaitDisk(server);
        }
        return missed.isEmpty() && result[0];
    }

    /** 不屬於任何區域的資料，在全域執行緒整理並排入寫入，不等硬碟。 */
    private static boolean saveShared(final MinecraftServer server, final boolean silent, final boolean force) {
        boolean saved = SharedDataSaver.saveGlobal(server);
        for (final ServerLevel level : server.getAllLevels()) {
            if (!silent) {
                LOGGER.info("Saving chunks for level '{}'/{}", level, level.dimension().identifier());
            }
            if (force || !level.noSave) {
                saved &= SharedDataSaver.saveLevel(level);
            }
        }
        if (server.storageSource.checkForLowDiskSpace()) {
            server.sendLowDiskSpaceWarning();
        }
        return saved;
    }

    /** @return 關閉伺服器時沒有等到時是 false：區域不會再執行 */
    private static boolean awaitRegions(final CompletableFuture<?> pending) {
        while (true) {
            try {
                pending.get(100L, TimeUnit.MILLISECONDS);
                return true;
            } catch (final TimeoutException ex) {
                if (SyncCalls.isClosed()) {
                    return false;
                }
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            } catch (final ExecutionException ex) {
                return true; // 已經印出原因
            }
        }
    }

    /** 等到上面排入的資料都寫進硬碟。 */
    private static void awaitDisk(final MinecraftServer server) {
        server.getDataStorage().lightcone$awaitWrites();
        for (final ServerLevel level : server.getAllLevels()) {
            level.getDataStorage().lightcone$awaitWrites();
            MoonriseRegionFileIO.lightcone$awaitQueued(level);
            try {
                MoonriseRegionFileIO.flushRegionStorages(level);
            } catch (final IOException ex) {
                LOGGER.error("無法確認世界 {} 的區塊已經寫入硬碟", level.dimension().identifier(), ex);
            }
        }
    }

    private record World(MinecraftServer server, ServerLevel level, boolean chunks) implements SaveSteps.World {

        @Override
        public List<LongArrayList> regions() {
            final List<LongArrayList> regions = new ArrayList<>();
            this.level.regioniser.computeForAllRegions(region -> {
                final LongArrayList sections = new LongArrayList();
                region.getOwnedSectionsUnsynchronised().forEachRemaining((long section) -> sections.add(section));
                regions.add(sections);
            });
            return regions;
        }

        private int chunkX(final long section) {
            return CoordinateUtils.getChunkX(section) << this.level.moonrise$getRegionChunkShift();
        }

        private int chunkZ(final long section) {
            return CoordinateUtils.getChunkZ(section) << this.level.moonrise$getRegionChunkShift();
        }

        @Override
        public boolean isLoaded(final long section) {
            return !this.level.lightcone$state.isClosed() && this.level.regioniser.getRegionAtSynchronised(this.chunkX(section), this.chunkZ(section)) != null;
        }

        @Override
        public void run(final long section, final Runnable work, final Runnable unloaded) {
            final BooleanSupplier open = this.level.lightcone$state.unlessUnloaded(unloaded);
            RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(this.level, this.chunkX(section), this.chunkZ(section), () -> {
                if (open.getAsBoolean()) {
                    work.run();
                }
            });
        }

        @Override
        public LongIterator current() {
            return TickRegionScheduler.getCurrentRegion().getOwnedSectionsUnsynchronised();
        }

        @Override
        public void save() {
            this.server.getPlayerList().saveAll(); // 只儲存屬於目前區域的玩家
            if (this.chunks) {
                this.level.moonrise$getChunkTaskScheduler().chunkHolderManager.saveAllChunksRegionised(false, false, false, false, true, false, true);
            }
        }
    }

    private record Players(MinecraftServer server, long started) implements SaveSteps.Players<ServerPlayer> {

        @Override
        public List<ServerPlayer> online() {
            return List.copyOf(this.server.getPlayerList().getPlayers());
        }

        @Override
        public boolean isSaved(final ServerPlayer player) {
            // 離線時的存檔是最後一次，之後不會再寫入
            return player.lightcone$savedOnLeave || player.lastSave - this.started >= 0L;
        }

        @Override
        public boolean run(final ServerPlayer player, final Runnable work, final Runnable left) {
            return player.getBukkitEntity().taskScheduler.schedule(entity -> work.run(), entity -> left.run(), 1L);
        }

        @Override
        public void save(final ServerPlayer player) {
            this.server.getPlayerList().save(player);
        }
    }
}
