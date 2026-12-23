package lightcone.waypoint;

import java.util.UUID;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointTransmitter;

/** 一個會出現在定位列上的實體。只有擁有實體的區域可以修改，其他區域只讀取 {@link #state()}。 */
public final class WaypointSource {

    final UUID uuid;
    final WaypointTransmitter transmitter;

    WaypointBoard board;
    /** 發送範圍大於 0。潛行時不成立，但仍留在 {@link WaypointBoard}，接收者不必重新整理名單。 */
    volatile boolean transmitting;
    /** 隊伍或自訂顏色可能改變了，由擁有者下一次發布時重新計算。 */
    volatile boolean iconChanged = true;
    Waypoint.Icon icon;

    private volatile WaypointState state;

    public WaypointSource(final UUID uuid, final WaypointTransmitter transmitter) {
        this.uuid = uuid;
        this.transmitter = transmitter;
    }

    /** 目前不該被任何人看到時是 null。 */
    public WaypointState state() {
        return this.state;
    }

    public void publish(final WaypointState next) {
        final WaypointBoard board = this.board;
        if (board == null || this.state == next) {
            return;
        }
        this.state = next;
        board.changed(); // 必須在寫入狀態之後
    }

    public void join(final WaypointBoard next) {
        if (this.board == next) {
            return;
        }
        this.leave();
        this.board = next;
        next.add(this);
    }

    public void leave() {
        final WaypointBoard previous = this.board;
        if (previous != null) {
            this.state = null;
            this.board = null;
            previous.remove(this);
        }
    }
}
