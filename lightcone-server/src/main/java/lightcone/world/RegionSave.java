package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/**
 * 儲存一個區域的區塊與玩家（Canvas 的外掛 API）。
 *
 * <p>記下的是要求當時的區段，不是區域：等到執行時區域可能已經合併或分割，每個區段都要由目前擁有它的區域儲存。
 */
public final class RegionSave {

    private final ServerLevel level;
    private final LongOpenHashSet remaining;
    private final boolean flush;
    private final CompletableFuture<Void> result = new CompletableFuture<>();

    private RegionSave(final ServerLevel level, final LongArrayList sections, final boolean flush) {
        this.level = level;
        this.remaining = new LongOpenHashSet(sections);
        this.flush = flush;
    }

    /** @return 全部存完時完成；存檔失敗時是那個例外。區塊已經卸載的部分在卸載時存過，不再等待 */
    public static CompletableFuture<Void> start(final ServerLevel level, final LongArrayList sections, final boolean flush) {
        final RegionSave save = new RegionSave(level, sections, flush);
        save.next();
        return save.result;
    }

    /** 同時只有一個區域在執行，由排程交接。 */
    private void next() {
        for (final LongIterator iterator = this.remaining.iterator(); iterator.hasNext(); ) {
            final long section = iterator.nextLong();
            final int shift = this.level.moonrise$getRegionChunkShift();
            final int chunkX = CoordinateUtils.getChunkX(section) << shift;
            final int chunkZ = CoordinateUtils.getChunkZ(section) << shift;
            if (this.level.lightcone$state.isClosed() || this.level.regioniser.getRegionAtSynchronised(chunkX, chunkZ) == null) {
                iterator.remove();
                continue;
            }
            final BooleanSupplier open = this.level.lightcone$state.unlessUnloaded(() -> this.result.complete(null));
            RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(this.level, chunkX, chunkZ, () -> {
                if (open.getAsBoolean()) {
                    this.save(section);
                }
            });
            return;
        }
        this.result.complete(null);
    }

    private void save(final long section) {
        try {
            this.level.moonrise$getChunkTaskScheduler().chunkHolderManager.saveAllChunksRegionised(this.flush, false, false, false, true, true, true);
            MinecraftServer.getServer().getPlayerList().saveAll(); // 只儲存屬於目前區域的玩家
        } catch (final Throwable thrown) {
            this.result.completeExceptionally(thrown);
            return;
        }
        this.remaining.remove(section);
        TickRegionScheduler.getCurrentRegion().getOwnedSectionsUnsynchronised().forEachRemaining((long owned) -> this.remaining.remove(owned));
        this.next();
    }
}
