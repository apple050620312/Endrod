package lightcone.tracker;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.misc.NearbyPlayers;
import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Arrays;
import java.util.List;
import lightcone.config.LightConeConfig;
import lightcone.parallel.ParallelRegion;
import lightcone.parallel.WorkKind;
import lightcone.schedule.RegionHelpers;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerVelocityEvent;

/**
 * 一個區域的實體追蹤。
 *
 * <p>先平行找出「看得到的狀態和目前記錄不同」的配對，再由區域執行緒依原本的順序，只對這些配對執行原本的
 * 判斷與更新。篩選結果只決定要不要重新確認，不直接套用。
 *
 * <p>外掛可能在追蹤途中改變可見性，或把玩家傳送到別的區域，所以執行外掛之前就停止收集封包、放掉所有玩家，
 * 剩下的實體一律用原本的方式處理。送出收集的封包也可能執行外掛的封包監聽器。
 */
public final class TrackerPass {

    /** 篩選無法判斷，或需要清除離開的玩家：整個實體用原本的方式處理。 */
    public static final ServerPlayer[] RECHECK_ALL = new ServerPlayer[0];

    /** 附近沒有玩家，原本也沒有人看得到：用原本的方式處理，但不會通知外掛。 */
    public static final ServerPlayer[] NOBODY_NEARBY = new ServerPlayer[0];

    /** 實體或追蹤器的類別來自外掛，連判斷可見性都會執行外掛的程式。 */
    public static final ServerPlayer[] PLUGIN_CLASS = new ServerPlayer[0];

    private static final ServerPlayer[] NO_PLAYERS = new ServerPlayer[0];

    private final ParallelRegion region;
    // 各區域的玩家密度差很多，單項成本分開估計。
    private final WorkKind kind = new WorkKind("實體追蹤", 500.0);
    private NearbyPlayers.TrackedChunk[] chunks = new NearbyPlayers.TrackedChunk[0];
    /** 篩選時區塊的 {@code getUpdateCount()}；套用時不同代表附近的玩家已經改變。 */
    private long[] updateCounts = new long[0];
    private ServerPlayer[][] changes = new ServerPlayer[0][];
    private ServerPlayer[] players = NO_PLAYERS;
    private int count;
    private boolean filtered;

    public TrackerPass(final Object owner) {
        this.region = new ParallelRegion(owner);
    }

    /**
     * 執行外掛的程式之前，由可能在追蹤途中執行的共用入口呼叫。目前執行緒不在追蹤途中，也沒有省下的視線檢查時，不做任何事。
     *
     * <p>{@link #update} 已經列舉會通知外掛的情況，讓整個實體從頭走原本的流程；這裡處理沒有列舉到的。
     */
    public static void beforePluginCode() {
        final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (worldData == null) {
            return;
        }
        if (worldData.lightcone$tracker.filtered) {
            worldData.lightcone$tracker.pluginsMayRun();
        }
        if (worldData.lightcone$pendingSight != null) {
            worldData.lightcone$pendingSight.resolve();
        }
    }

    public static boolean isEnabled() {
        return RegionHelpers.isEnabled() && LightConeConfig.get().parallel.entityTracker();
    }

    /** 必須和 {@link #end()} 成對；失敗時也要呼叫 {@link #end()}。 */
    public void begin(final Entity[] entities, final int count, final List<ServerPlayer> localPlayers, final NearbyPlayers nearbyPlayers) {
        this.players = localPlayers.toArray(NO_PLAYERS);
        for (final ServerPlayer player : this.players) {
            player.lightcone$viewer = new Viewer(player);
        }
        if (this.chunks.length < count) {
            final int capacity = Math.max(count, this.chunks.length * 2);
            this.chunks = new NearbyPlayers.TrackedChunk[capacity];
            this.updateCounts = new long[capacity];
            this.changes = new ServerPlayer[capacity][];
        }
        this.count = count;
        final NearbyPlayers.TrackedChunk[] chunks = this.chunks;
        final long[] updateCounts = this.updateCounts;
        final ServerPlayer[][] changes = this.changes;
        RegionHelpers.compute(this.region, this.kind, count, i -> {
            final Entity entity = entities[i];
            final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
            if (tracker == null) {
                changes[i] = RECHECK_ALL; // 輪到這個實體時可能已經有追蹤器
                return;
            }
            final NearbyPlayers.TrackedChunk chunk = nearbyPlayers.getChunk(entity.chunkPosition());
            chunks[i] = chunk;
            updateCounts[i] = chunk == null ? 0L : chunk.getUpdateCount();
            changes[i] = tracker.lightcone$findChanges(chunk);
        });
        this.filtered = true;
        this.openBatches();
    }

    /**
     * 更新第 {@code index} 個實體的觀看者；回傳 {@code false} 代表呼叫者要用原本的方式處理，但要先以 {@link #hasLeft} 確認
     * 實體還在這個區域。
     */
    public boolean update(final int index, final ChunkMap.TrackedEntity tracker) {
        if (!this.filtered) {
            // 外掛可能已經改變任何狀態，篩選結果不能再用。
            return false;
        }
        final ServerPlayer[] changes = this.changes[index];
        if (changes == NOBODY_NEARBY) {
            return false;
        }
        if (changes == PLUGIN_CLASS) {
            this.pluginsMayRun();
            return false;
        }
        final NearbyPlayers.TrackedChunk chunk = this.chunks[index];
        final long updateCount = this.updateCounts[index];
        if (changes == null && chunk.getUpdateCount() == updateCount) {
            tracker.lightcone$applyChanges(this, chunk, updateCount, NO_PLAYERS);
            return true;
        }
        if (hasListeners(PlayerTrackEntityEvent.getHandlerList()) || hasListeners(PlayerUntrackEntityEvent.getHandlerList())
            || hasListeners(EntityEquipmentChangedEvent.getHandlerList()) || hasListeners(PlayerArmorChangeEvent.getHandlerList())) {
            this.pluginsMayRun();
            return false;
        }
        if (changes == null || changes == RECHECK_ALL || chunk.getUpdateCount() != updateCount) {
            return false;
        }
        tracker.lightcone$applyChanges(this, chunk, updateCount, changes);
        return true;
    }

    /** 篩選結果是否仍然可用；執行過外掛就不行。 */
    public boolean isFiltered() {
        return this.filtered;
    }

    /**
     * 外掛在這次追蹤途中把實體移出這個區域了嗎？處理的順序是開始時的快照，仍然會輪到它，
     * 但它的觀看者和資料已經屬於另一個區域，不可以再處理。
     *
     * <p>要看它還在不在清單上，不能看現在有沒有權限存取：外掛持有獨占時，別的區域也可以存取。
     *
     * @param current 這個區域目前的追蹤清單，不是開始時的快照
     */
    public boolean hasLeft(final Entity entity, final ReferenceList<Entity> current) {
        return !this.filtered && !current.contains(entity);
    }

    /** 送出實體變更之前呼叫，之後要以 {@link #hasLeft} 確認實體還在這個區域。 */
    public void beforeSendChanges(final Entity entity) {
        if (entity.syncVelocity && this.filtered && entity instanceof ServerPlayer && hasListeners(PlayerVelocityEvent.getHandlerList())) {
            this.pluginsMayRun();
        }
    }

    public void end() {
        try {
            this.release();
        } finally {
            // 避免留住已經移除的玩家與區塊。
            Arrays.fill(this.chunks, 0, this.count, null);
            Arrays.fill(this.changes, 0, this.count, null);
            this.count = 0;
        }
    }

    /**
     * 外掛可能中斷連線或切換協定，這些不經過收集，所以先把已收集的封包送出，之後也不再收集。
     *
     * <p>外掛也可能把玩家傳送到別的區域，之後那個區域隨時會開始使用同一個連線，所以這裡就要放掉所有玩家，
     * 不能等到 {@link #end()}。
     */
    private void pluginsMayRun() {
        this.release();
    }

    private void release() {
        this.filtered = false;
        final ServerPlayer[] players = this.players;
        this.players = NO_PLAYERS;
        final Connection[] waiting = new Connection[players.length];
        int count = 0;
        for (final ServerPlayer player : players) {
            player.lightcone$viewer = null;
            final Connection connection = player.connection.connection;
            if (connection.lightcone$queueBatch()) {
                waiting[count++] = connection;
            }
        }
        // 外掛的封包監聽器會在這裡執行，所以上面要先處理完所有玩家。
        for (int i = 0; i < count; ++i) {
            waiting[i].lightcone$flushBatch();
        }
    }

    private void openBatches() {
        final ServerPlayer[] players = this.players;
        // 還有上一次留下的封包時先送出。途中可能執行外掛而放掉所有玩家，這時不可以再開始收集，否則沒有人負責送出
        for (final ServerPlayer player : players) {
            player.connection.connection.lightcone$closeBatch();
        }
        if (this.players != players) {
            return;
        }
        for (final ServerPlayer player : players) {
            player.connection.connection.lightcone$openBatch();
        }
    }

    private static boolean hasListeners(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }
}
