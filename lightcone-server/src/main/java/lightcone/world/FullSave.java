package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import lightcone.schedule.SyncCalls;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * 伺服器執行中儲存全部資料。玩家與區塊由各自的區域儲存，其餘在全域執行緒儲存。
 *
 * <p>呼叫的執行緒會等到全部完成，所以不可以從任何區域或全域執行緒呼叫。
 */
public final class FullSave {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long PLAYER_LIMIT_MILLIS = 10_000L;

    private FullSave() {}

    /** @return 有玩家沒存到，或關閉伺服器時沒有做完時是 false。關閉伺服器時剩下的由關閉流程儲存 */
    public static boolean run(final MinecraftServer server, final boolean silent, final boolean flush, final boolean force) {
        final List<World> worlds = new ArrayList<>();
        for (final ServerLevel level : server.getAllLevels()) {
            worlds.add(new World(server, level, force || !level.noSave));
        }
        final List<ServerPlayer> missed = new SaveSteps<>(new Players(server, System.nanoTime()), SyncCalls::isClosed, PLAYER_LIMIT_MILLIS).run(worlds);
        if (missed == null) {
            return false;
        }
        for (final ServerPlayer player : missed) {
            LOGGER.warn("沒有等到 {} 進入任何區域，這次沒有儲存他的資料", player.getScoreboardName());
        }
        if (flush) {
            // 先在這裡等區塊寫完，全域執行緒就不必等
            MoonriseRegionFileIO.flush(server);
        }
        final boolean[] result = new boolean[1];
        return SyncCalls.call(() -> result[0] = server.saveEverything(silent, flush, force)) && result[0] && missed.isEmpty();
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
