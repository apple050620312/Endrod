package lightcone.waypoint;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.waypoints.Waypoint;

/** 定位列上一個發送者的狀態。內容不會改變，所有區域都可以讀取。 */
public final class WaypointState {

    final UUID uuid;
    final double x;
    final double y;
    final double z;
    final BlockPos block;
    final ChunkPos chunk;
    final double range;
    final boolean spectator;
    final boolean visibleByDefault;
    /** 不可以再修改；實體自己的圖示會被指令改寫，要傳入複本。 */
    final Waypoint.Icon icon;

    // 多位接收者需要相同的封包。兩個執行緒同時建立時內容相同，用哪一個都可以
    private Packet<?> trackBlock;
    private Packet<?> updateBlock;

    public WaypointState(final UUID uuid, final double x, final double y, final double z, final BlockPos block, final ChunkPos chunk,
                         final double range, final boolean spectator, final boolean visibleByDefault, final Waypoint.Icon icon) {
        this.uuid = uuid;
        this.x = x;
        this.y = y;
        this.z = z;
        this.block = block;
        this.chunk = chunk;
        this.range = range;
        this.spectator = spectator;
        this.visibleByDefault = visibleByDefault;
        this.icon = icon;
    }

    boolean matches(final double x, final double y, final double z, final double range, final boolean spectator, final boolean visibleByDefault,
                    final Waypoint.Icon icon) {
        return this.x == x && this.y == y && this.z == z && this.range == range && this.spectator == spectator
            && this.visibleByDefault == visibleByDefault && sameIcon(this.icon, icon);
    }

    static boolean sameIcon(final Waypoint.Icon a, final Waypoint.Icon b) {
        return a == b || a.style == b.style && a.color.equals(b.color);
    }

    Packet<?> trackBlockPacket() {
        Packet<?> packet = this.trackBlock;
        if (packet == null) {
            this.trackBlock = packet = ClientboundTrackedWaypointPacket.addWaypointPosition(this.uuid, this.icon, this.block);
        }
        return packet;
    }

    Packet<?> updateBlockPacket() {
        Packet<?> packet = this.updateBlock;
        if (packet == null) {
            this.updateBlock = packet = ClientboundTrackedWaypointPacket.updateWaypointPosition(this.uuid, this.icon, this.block);
        }
        return packet;
    }
}
