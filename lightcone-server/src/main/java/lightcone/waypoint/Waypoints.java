package lightcone.waypoint;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.player.ChunkSystemServerPlayer;
import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * 把實體接到定位列。
 *
 * <p>玩家每個 tick 發布一次狀態，所以其他人最多晚一個 tick 看到。其他實體移動時直接發布。
 */
public final class Waypoints {

    private Waypoints() {}

    /** 實體加入世界，或在世界上重新開始發送。可以重複呼叫。 */
    public static void show(final WaypointBoard board, final LivingEntity entity) {
        WaypointSource source = entity.lightcone$waypoint;
        if (source == null) {
            entity.lightcone$waypoint = source = new WaypointSource(entity.getUUID(), entity);
        }
        source.transmitting = true;
        source.iconChanged = true;
        source.join(board);
        if (!(entity instanceof ServerPlayer)) {
            publish(source, entity);
        }
    }

    /** 實體不再發送。還在世界上的留在名單裡，之後可能很快又開始發送，例如潛行。 */
    public static void hide(final LivingEntity entity) {
        final WaypointSource source = entity.lightcone$waypoint;
        if (source == null || isMoving(entity)) {
            return;
        }
        source.transmitting = false;
        source.publish(null);
        if (entity.isRemoved()) {
            source.leave();
        }
    }

    /** 實體的位置改變。 */
    public static void moved(final Entity entity) {
        if (entity instanceof final ServerPlayer player) {
            player.lightcone$waypoints.changed();
        } else if (entity instanceof final LivingEntity living && living.lightcone$waypoint != null) {
            publish(living.lightcone$waypoint, living);
        }
    }

    /** 不是玩家的實體每個 tick 呼叫一次，處理剛加入世界與隊伍改變。 */
    public static void tick(final LivingEntity entity) {
        if (!(entity instanceof ServerPlayer)) {
            entity.lightcone$waypoint.iconChanged = true;
            publish(entity.lightcone$waypoint, entity);
        }
    }

    /** 玩家這個 tick 的移動都處理完之後呼叫。 */
    public static void tick(final ServerPlayer player) {
        if (!player.valid) {
            return;
        }
        if (player.lightcone$waypoint != null) {
            publish(player.lightcone$waypoint, player);
        }
        player.lightcone$waypoints.tick();
    }

    /** 玩家離開世界，或接收範圍變成 0。和原版相同，後者也會停止發送。 */
    public static void removePlayer(final ServerPlayer player) {
        if (isMoving(player)) {
            return;
        }
        player.lightcone$waypoints.leave(player.getRemovalReason() != Entity.RemovalReason.UNLOADED_WITH_PLAYER);
        hide(player);
    }

    /** 玩家已經離線，不論之前在哪裡都不可以留在名單上。 */
    public static void disconnected(final ServerPlayer player) {
        player.lightcone$waypoints.leave(false);
        if (player.lightcone$waypoint != null) {
            player.lightcone$waypoint.leave();
        }
    }

    /** 隊伍改變。可能由任何執行緒呼叫，由擁有者下一個 tick 重新計算。 */
    public static void iconChanged(final WaypointTransmitter waypoint) {
        if (waypoint instanceof final LivingEntity entity && entity.lightcone$waypoint != null) {
            entity.lightcone$waypoint.iconChanged = true;
        }
    }

    public static Set<WaypointTransmitter> transmitters(final WaypointBoard board) {
        final Set<WaypointTransmitter> result = new LinkedHashSet<>();
        for (final WaypointSource source : board.sources()) {
            if (source.transmitting) {
                result.add(source.transmitter);
            }
        }
        return result;
    }

    /** 在同一個世界跨區域傳送時會短暫移出世界。原版只是移動，所以連線要保留。 */
    private static boolean isMoving(final LivingEntity entity) {
        return entity instanceof final ServerPlayer player && player.lightcone$movingInWorld;
    }

    private static void publish(final WaypointSource source, final LivingEntity entity) {
        final WaypointBoard board = source.board;
        if (board == null) {
            return;
        }
        // 第一次 tick 之前位置還沒有確定，原版也不顯示
        if (!source.transmitting || !board.enabled() || entity.lightcone$isFirstTick()) {
            source.publish(null);
            return;
        }
        if (source.iconChanged) {
            source.iconChanged = false;
            final Waypoint.Icon own = entity.waypointIcon();
            Waypoint.Icon icon = own.cloneAndAssignStyle(entity);
            if (icon == own) {
                icon = new Waypoint.Icon();
                icon.copyFrom(own);
            }
            source.icon = icon;
        }
        final double x = entity.getX();
        final double y = entity.getY();
        final double z = entity.getZ();
        final double range = entity.getAttributeValue(Attributes.WAYPOINT_TRANSMIT_RANGE);
        final boolean spectator = entity.isSpectator();
        final boolean visible = entity.visibleByDefault;
        final WaypointState state = source.state();
        if (state == null || !state.matches(x, y, z, range, spectator, visible, source.icon)) {
            source.publish(new WaypointState(
                source.uuid, x, y, z, entity.blockPosition(), entity.chunkPosition(), range, spectator, visible, source.icon
            ));
        }
    }

    /** 一次檢查送出的封包合併成一次寫入。 */
    public static final class PlayerViewer implements WaypointReceiver.Viewer {

        private final ServerPlayer player;
        private boolean batching;

        public PlayerViewer(final ServerPlayer player) {
            this.player = player;
        }

        @Override
        public UUID uuid() {
            return this.player.getUUID();
        }

        @Override
        public double x() {
            return this.player.getX();
        }

        @Override
        public double y() {
            return this.player.getY();
        }

        @Override
        public double z() {
            return this.player.getZ();
        }

        @Override
        public boolean spectator() {
            return this.player.isSpectator();
        }

        @Override
        public double range() {
            return this.player.getAttributeValue(Attributes.WAYPOINT_RECEIVE_RANGE);
        }

        @Override
        public boolean canSee(final UUID source, final boolean visibleByDefault) {
            return visibleByDefault ^ this.player.getBukkitEntity().lightcone$invertedVisibility().containsKey(source);
        }

        @Override
        public boolean isRiding(final UUID source) {
            for (Entity vehicle = this.player.getVehicle(); vehicle != null; vehicle = vehicle.getVehicle()) {
                if (vehicle.getUUID().equals(source)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean hasChunk(final ChunkPos chunk) {
            final RegionizedPlayerChunkLoader.PlayerChunkLoaderData loader = ((ChunkSystemServerPlayer)this.player).moonrise$getChunkLoader();
            return loader != null && loader.getSentChunksRaw().contains(CoordinateUtils.getChunkKey(chunk));
        }

        @Override
        public void send(final Packet<?> packet) {
            if (!this.batching) {
                this.batching = true;
                this.player.connection.connection.lightcone$openBatch();
            }
            this.player.connection.send(packet);
        }

        @Override
        public void sent() {
            if (this.batching) {
                this.batching = false;
                this.player.connection.connection.lightcone$closeBatch();
            }
        }
    }
}
