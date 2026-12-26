package lightcone.world;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import lightcone.event.CanvasEvents;
import lightcone.plugin.ActionHold;
import lightcone.plugin.ExclusiveCommands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raids;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.bukkit.event.world.WorldSaveEvent;
import org.slf4j.Logger;

/**
 * 定期儲存整個世界共用的資料，當機時才不會退回上次正常關機的狀態。
 *
 * <p>多數共用資料只由全域執行緒寫入，直接在全域 tick 編碼。突襲與龍戰由所在的區域寫入，
 * 要送到那個區域，在兩個工作單位之間編碼，其他區域不必停下來。寫入磁碟都在背景執行。
 */
public final class SharedDataSaver {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_MOVES = 4;
    private static final int MAX_ATTEMPTS = 3;
    /** 監聽者可能走訪整個世界的實體，例如把資料寫進實體，讓這次存檔一起存到。 */
    private static final ActionHold.Events EVENTS = ActionHold.events(WorldSaveEvent.getHandlerList());

    private SharedDataSaver() {}

    /** 只由全域 tick 呼叫。週期與 Paper 相同，由 {@code ticks-per.autosave} 決定。 */
    public static void tick(final MinecraftServer server, final long globalTick) {
        final int period = server.autosavePeriod;
        if (period <= 0 || globalTick % period != 0L) {
            return;
        }
        save(server);
    }

    /** 只由全域執行緒呼叫。 */
    public static void save(final MinecraftServer server) {
        // 這裡丟出例外會讓整台伺服器停止，存檔失敗時留到下一個週期再試
        saveGlobal(server);
        beforeEvents(CanvasEvents.NONE);
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.paperConfig().chunks.autoSaveInterval.value() > 0 && !level.lightcone$state.isClosed()) {
                try {
                    level.saveIncrementally(true);
                } catch (final RuntimeException ex) {
                    LOGGER.error("無法儲存世界 {} 的共用資料，下一個週期會再試", level.dimension().identifier(), ex);
                }
            }
        }
    }

    /** 整理全伺服器共用的資料並排入寫入，只由全域執行緒呼叫。 */
    static boolean saveGlobal(final MinecraftServer server) {
        for (int attempt = 1; ; ++attempt) {
            try {
                server.saveGlobalData(false);
                return true;
            } catch (final RuntimeException ex) {
                server.getScoreboard().lightcone$retrySave();
                // 計分板還沒有鎖，整理分數時可能剛好遇到其他區域加分
                if (attempt == MAX_ATTEMPTS || !(ex instanceof ConcurrentModificationException)) {
                    LOGGER.error("無法儲存全伺服器共用的資料，下一個週期會再試", ex);
                    return false;
                }
            }
        }
    }

    /** 整理一個世界不屬於任何區域的資料並排入寫入，突襲與龍戰送到所在的區域編碼。只由全域執行緒呼叫，不通知外掛。 */
    static boolean saveLevel(final ServerLevel level) {
        try {
            level.saveLevelData(false);
            saveRegionOwned(level);
            return true;
        } catch (final RuntimeException ex) {
            LOGGER.error("無法儲存世界 {} 的共用資料，下一個週期會再試", level.dimension().identifier(), ex);
            return false;
        }
    }

    /** 通知外掛即將執行 {@code /save-all}，只由全域執行緒呼叫。 */
    static void notifyPlugins(final Iterable<ServerLevel> levels, final boolean force) {
        beforeEvents(CanvasEvents.SAVE);
        for (final ServerLevel level : levels) {
            if ((force || !level.noSave) && !level.lightcone$state.isClosed()) { // 前面的處理函式可能卸載了這個世界
                CanvasEvents.call(new WorldSaveEvent(level.getWorld()), CanvasEvents.SAVE);
            }
        }
    }

    private static void beforeEvents(final int groups) {
        if (CanvasEvents.isHeard(WorldSaveEvent.getHandlerList(), groups)) {
            ActionHold.beforeAction(EVENTS);
        }
    }

    /** 由區域寫入，現在只有擁有它的區域可以編碼的資料。關閉伺服器後或所有區域都停住時，由一般流程直接編碼。 */
    public static boolean isRegionOwned(final SavedData data) {
        return (data instanceof Raids || data instanceof EnderDragonFight) && !isStopped();
    }

    private static boolean isStopped() {
        return TickThread.isShutdownThread() || ExclusiveCommands.isHeld();
    }

    /** 把 {@link #isRegionOwned} 的資料送到所在區域編碼。什麼時候排入寫入，見 {@link WorldState#encoding()}。 */
    public static void saveRegionOwned(final ServerLevel level) {
        if (isStopped()) {
            return;
        }
        final SavedDataStorage storage = level.getDataStorage();
        final EnderDragonFight fight = level.getDragonFight();
        if (fight != null && fight.isDirty()) {
            track(level, call(level, fight.origin, () -> {
                storage.lightcone$saveNow(EnderDragonFight.TYPE, fight);
                return CompletableFuture.completedFuture(null);
            }));
        }
        final Raids raids = level.getRaids();
        if (raids.isDirty()) {
            track(level, saveRaids(level, raids, storage));
        }
    }

    private static void track(final ServerLevel level, final CompletableFuture<?> saving) {
        level.lightcone$state.encode(saving.handle((ignored, failure) -> {
            final Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            if (cause != null && !(cause instanceof CancellationException)) { // 取消代表世界已經卸載，卸載時存過了
                LOGGER.error("無法儲存世界 {} 的突襲或龍戰，下一個週期會再試", level.dimension().identifier(), cause);
            }
            return null;
        }));
    }

    /**
     * 各場突襲可能在不同區域，分別編碼後再合成一份。
     *
     * <p>不清除「需要存檔」的旗標：途中關閉伺服器時，這份合成不會完成，要靠關閉流程完整地再存一次。
     *
     * @return 有一場編碼失敗時整份都不寫入，磁碟上仍是上一次完整的內容
     */
    private static CompletableFuture<?> saveRaids(final ServerLevel level, final Raids raids, final SavedDataStorage storage) {
        final long save = raids.lightcone$beginSave();
        final RegistryOps<Tag> ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        final List<CompletableFuture<Tag>> packing = new ArrayList<>();
        raids.raidMap.values().forEach(raid -> packing.add(packRaid(level, raids, raid, ops, 0)));
        return CompletableFuture.allOf(packing.toArray(CompletableFuture[]::new)).thenRun(() -> {
            final ListTag packed = new ListTag();
            for (final CompletableFuture<Tag> next : packing) {
                final Tag tag = next.join();
                if (tag != null) { // 途中結束的突襲
                    packed.add(tag);
                }
            }
            storage.lightcone$write(Raids.TYPE, raids.lightcone$pack(packed), () -> raids.lightcone$endSave(save));
        });
    }

    private static CompletableFuture<Tag> packRaid(final ServerLevel level, final Raids raids, final Raid raid, final RegistryOps<Tag> ops, final int moves) {
        final BlockPos center = raid.getCenter();
        return call(level, center, () -> {
            // 突襲中心會跟著村莊移動，送達時可能已經換了區域
            if (moves < MAX_MOVES && !TickThread.isTickThreadFor(level, raid.getCenter())) {
                return packRaid(level, raids, raid, ops, moves + 1);
            }
            try {
                return CompletableFuture.completedFuture(raids.lightcone$pack(raid, ops));
            } catch (final RuntimeException ex) {
                throw new IllegalStateException("Could not encode the raid at " + center, ex);
            }
        });
    }

    /** 在擁有這個位置的區域執行。世界先被卸載時取消。 */
    private static <T> CompletableFuture<T> call(final ServerLevel level, final BlockPos pos, final Supplier<CompletableFuture<T>> work) {
        final CompletableFuture<CompletableFuture<T>> result = new CompletableFuture<>();
        final BooleanSupplier open = level.lightcone$state.unlessUnloaded(() -> result.cancel(false));
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(level, pos.getX() >> 4, pos.getZ() >> 4, () -> {
            if (!open.getAsBoolean()) {
                return;
            }
            try {
                result.complete(work.get());
            } catch (final RuntimeException ex) {
                result.completeExceptionally(ex);
                WorldUnloadedException.rethrow(ex);
            }
        });
        return result.thenCompose(Function.identity());
    }
}
