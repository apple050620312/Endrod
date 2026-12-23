package lightcone.tracker;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * 判斷「這個玩家看不看得到某個實體」需要的玩家資料，平行計算前由區域執行緒取得。
 *
 * <p>{@link #sees} 的條件必須和 {@code ChunkMap.TrackedEntity#updatePlayer} 一致，更新上游時要一起核對。
 */
public final class Viewer {

    public final ServerPlayerConnection connection;
    /** 重生途中連線可能已經換人，外掛自訂的玩家可能覆寫讀取的方法，兩者都要用原本的方式處理。 */
    public final boolean usable;
    private final ServerPlayer player;
    private final double x;
    private final double y;
    private final double z;
    private final int viewRange;
    private final boolean owned;
    /** 對這個玩家反轉預設可見性的實體；沒有時為 {@code null}，省下讀取每個實體的 UUID。 */
    private final @Nullable Map<UUID, ?> inverted;

    Viewer(final ServerPlayer player) {
        this.player = player;
        this.connection = player.connection;
        this.usable = player.connection.getPlayer() == player && player.getClass() == ServerPlayer.class;
        this.x = player.getX();
        this.y = player.getY();
        this.z = player.getZ();
        this.viewRange = PlatformHooks.get().getSendViewDistance(player) * 16;
        this.owned = TickThread.isTickThreadFor(player);
        final Map<UUID, ?> inverted = player.getBukkitEntity().lightcone$invertedVisibility();
        this.inverted = inverted.isEmpty() ? null : inverted;
    }

    /**
     * 只讀取，不檢查執行緒，也不建立 Bukkit 物件。
     *
     * @param range 實體的追蹤距離
     * @param rangeY 垂直追蹤距離；-1 代表不限制
     */
    public boolean sees(final ChunkMap chunkMap, final Entity entity, final int range, final double rangeY) {
        final double dx = this.x - entity.getX();
        final double dz = this.z - entity.getZ();
        final double visibleRange = Math.min(range, this.viewRange);
        if (!(dx * dx + dz * dz <= visibleRange * visibleRange)) {
            return false;
        }
        if (rangeY != -1) {
            final double dy = this.y - entity.getY();
            if (!(dy * dy <= rangeY * rangeY)) {
                return false;
            }
        }
        if (!this.owned || !entity.broadcastToPlayer(this.player)
            || !chunkMap.isChunkTracked(this.player, entity.chunkPosition().x(), entity.chunkPosition().z())) {
            return false;
        }
        if (entity instanceof ServerPlayer other) {
            if (other.broadcastedDeath) {
                return false;
            }
            if (other.getUUID().equals(this.player.getUUID())) {
                return true; // CraftPlayer 以 UUID 判斷是不是自己
            }
        }
        return entity.visibleByDefault ^ (this.inverted != null && this.inverted.containsKey(entity.getUUID()));
    }
}
