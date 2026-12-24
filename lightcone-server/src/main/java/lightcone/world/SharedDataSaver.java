package lightcone.world;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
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
        for (int attempt = 1; ; ++attempt) {
            try {
                server.saveGlobalData(false);
                break;
            } catch (final RuntimeException ex) {
                server.getScoreboard().lightcone$retrySave();
                // 計分板還沒有鎖，整理分數時可能剛好遇到其他區域加分
                if (attempt == MAX_ATTEMPTS || !(ex instanceof ConcurrentModificationException)) {
                    LOGGER.error("無法儲存全伺服器共用的資料，下一個週期會再試", ex);
                    break;
                }
            }
        }
        for (final ServerLevel level : server.getAllLevels()) {
            if (level.paperConfig().chunks.autoSaveInterval.value() > 0) {
                try {
                    level.saveIncrementally(true);
                } catch (final RuntimeException ex) {
                    LOGGER.error("無法儲存世界 {} 的共用資料，下一個週期會再試", level.dimension().identifier(), ex);
                }
            }
        }
    }

    /** 由區域寫入的資料。伺服器執行中，只有擁有它的區域可以編碼。 */
    public static boolean isRegionOwned(final SavedData data) {
        return data instanceof Raids || data instanceof EnderDragonFight;
    }

    /** 把 {@link #isRegionOwned} 的資料送到所在區域編碼。關閉伺服器後沒有區域在執行，由一般流程直接編碼。 */
    public static void saveRegionOwned(final ServerLevel level) {
        if (TickThread.isShutdownThread()) {
            return;
        }
        final SavedDataStorage storage = level.getDataStorage();
        final EnderDragonFight fight = level.getDragonFight();
        if (fight != null && fight.isDirty()) {
            run(level, fight.origin, () -> storage.lightcone$saveNow(EnderDragonFight.TYPE, fight));
        }
        final Raids raids = level.getRaids();
        if (raids.isDirty()) {
            saveRaids(level, raids, storage);
        }
    }

    /**
     * 各場突襲可能在不同區域，分別編碼後再合成一份。
     *
     * <p>不清除「需要存檔」的旗標：途中關閉伺服器時，這份合成不會完成，要靠關閉流程完整地再存一次。
     */
    private static void saveRaids(final ServerLevel level, final Raids raids, final SavedDataStorage storage) {
        final List<Raid> all = new ArrayList<>();
        raids.raidMap.values().forEach(all::add);
        final ListTag packed = new ListTag();
        if (all.isEmpty()) {
            write(raids, storage, packed);
            return;
        }
        final RegistryOps<Tag> ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        final AtomicInteger remaining = new AtomicInteger(all.size());
        for (final Raid raid : all) {
            packRaid(level, raids, raid, ops, 0, tag -> {
                if (tag != null) {
                    synchronized (packed) {
                        packed.add(tag);
                    }
                }
                if (remaining.decrementAndGet() == 0) {
                    write(raids, storage, packed);
                }
            });
        }
    }

    private static void packRaid(final ServerLevel level, final Raids raids, final Raid raid, final RegistryOps<Tag> ops,
                                 final int moves, final java.util.function.Consumer<Tag> done) {
        final BlockPos center = raid.getCenter();
        run(level, center, () -> {
            // 突襲中心會跟著村莊移動，送達時可能已經換了區域
            if (moves < MAX_MOVES && !TickThread.isTickThreadFor(level, raid.getCenter())) {
                packRaid(level, raids, raid, ops, moves + 1, done);
                return;
            }
            final Tag tag;
            try {
                tag = raids.lightcone$pack(raid, ops); // 途中結束的突襲回傳 null
            } catch (final RuntimeException ex) {
                // 不呼叫 done，整份就不會寫入，磁碟上仍是上一次完整的內容
                LOGGER.error("無法儲存位於 {} 的突襲，下一個週期會再試", center, ex);
                return;
            }
            done.accept(tag);
        });
    }

    private static void write(final Raids raids, final SavedDataStorage storage, final ListTag packed) {
        final CompoundTag data;
        synchronized (packed) {
            data = raids.lightcone$pack(packed);
        }
        storage.lightcone$write(Raids.TYPE, data);
    }

    private static void run(final ServerLevel level, final BlockPos pos, final Runnable task) {
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(level, pos.getX() >> 4, pos.getZ() >> 4, task);
    }
}
