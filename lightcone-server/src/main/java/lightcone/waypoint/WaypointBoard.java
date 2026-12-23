package lightcone.waypoint;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一個世界的定位列名單，所有區域共用。
 *
 * <p>這裡只有名單與各發送者發布的狀態。誰看得到誰由接收者在自己的區域判斷，見 {@link WaypointReceiver}。
 */
public final class WaypointBoard {

    private static final WaypointSource[] EMPTY = new WaypointSource[0];

    private final Set<WaypointSource> members = new LinkedHashSet<>();
    private volatile WaypointSource[] sources = EMPTY;
    private final AtomicLong changes = new AtomicLong();
    private volatile boolean enabled;

    public WaypointBoard(final boolean enabled) {
        this.enabled = enabled;
    }

    /** {@code locator_bar} 遊戲規則。改變後，每位玩家在自己的下一個 tick 建立或移除連線。 */
    public void setEnabled(final boolean enabled) {
        this.enabled = enabled;
        this.changed();
    }

    public boolean enabled() {
        return this.enabled;
    }

    /** 內容不會改變；名單改變時換成新的陣列。 */
    WaypointSource[] sources() {
        return this.sources;
    }

    /** 接收者先讀這個值，再讀名單與狀態。途中有人改變時，下一個 tick 會再檢查一次。 */
    long changes() {
        return this.changes.get();
    }

    void changed() {
        this.changes.incrementAndGet();
    }

    void add(final WaypointSource source) {
        synchronized (this.members) {
            if (this.members.add(source)) {
                this.sources = this.members.toArray(EMPTY);
            }
        }
        this.changed();
    }

    void remove(final WaypointSource source) {
        synchronized (this.members) {
            if (this.members.remove(source)) {
                this.sources = this.members.toArray(EMPTY);
            }
        }
        this.changed();
    }
}
