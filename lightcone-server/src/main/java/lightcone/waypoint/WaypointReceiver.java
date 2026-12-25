package lightcone.waypoint;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * 一位玩家的定位列。只有擁有這位玩家的區域可以使用。
 *
 * <p>判斷條件、三種顯示方式與封包都和原版的 {@link WaypointTransmitter} 相同，差別是每個 tick 最多檢查一次，
 * 而且只讀取發送者發布的狀態。發送者與接收者都沒有改變時不檢查。
 */
public final class WaypointReceiver {

    /** 接收者自己的資料。 */
    public interface Viewer {
        UUID uuid();

        double x();

        double y();

        double z();

        boolean spectator();

        double range();

        boolean canSee(UUID source, boolean visibleByDefault);

        /** 接收者直接或間接騎在這個實體上。 */
        boolean isRiding(UUID source);

        /** 用戶端已經收到這個區塊。 */
        boolean hasChunk(ChunkPos chunk);

        void send(Packet<?> packet);

        /** 這次檢查送出的封包都已經交給 {@link #send}。 */
        void sent();
    }

    private static final int BLOCK = 0;
    private static final int CHUNK = 1;
    private static final int AZIMUTH = 2;
    private static final float ANGLE_STEP = 0.008726646F;

    private static final WaypointSource[] NO_SOURCES = new WaypointSource[0];

    private static final class Link {
        final Waypoint.Icon icon;
        final int type;
        BlockPos block;
        ChunkPos chunk;
        float angle;

        Link(final Waypoint.Icon icon, final int type) {
            this.icon = icon;
            this.type = type;
        }
    }

    private final Viewer viewer;
    private WaypointBoard board;
    private long seen;
    private boolean dirty;
    // 三個陣列的索引相同
    private WaypointSource[] sources = NO_SOURCES;
    private WaypointState[] states = new WaypointState[0];
    private Link[] links = new Link[0];
    private int linked;

    public WaypointReceiver(final Viewer viewer) {
        this.viewer = viewer;
    }

    /** 接收者可能移動了，或收到了更多區塊。 */
    public void changed() {
        this.dirty = true;
    }

    public void join(final WaypointBoard next) {
        if (this.board != next) {
            this.leave(true);
            this.board = next;
        }
        this.dirty = true;
    }

    /** @param notify 是否通知用戶端；正在離線時不需要 */
    public void leave(final boolean notify) {
        this.clear(notify);
        this.board = null;
    }

    private void clear(final boolean notify) {
        final boolean sending = this.linked != 0 && notify;
        if (sending) {
            for (int i = 0; i < this.links.length; ++i) {
                if (this.links[i] != null) {
                    this.viewer.send(ClientboundTrackedWaypointPacket.removeWaypoint(this.sources[i].uuid));
                }
            }
        }
        this.linked = 0;
        // 重新啟用時名單一定不同，才會全部重新檢查
        this.sources = NO_SOURCES;
        this.states = new WaypointState[0];
        this.links = new Link[0];
        if (sending) {
            this.viewer.sent(); // 可能執行外掛的封包監聽器，所以放在最後
        }
    }

    public void tick() {
        final WaypointBoard board = this.board;
        if (board == null) {
            return;
        }
        if (!board.enabled()) {
            if (this.sources.length != 0) {
                this.clear(true);
            }
            return;
        }
        final long changes = board.changes();
        if (!this.dirty && changes == this.seen) {
            return;
        }
        boolean all = this.dirty;
        this.dirty = false;
        this.seen = changes;

        final WaypointSource[] sources = board.sources();
        if (sources != this.sources) {
            this.realign(sources);
            all = true;
        }
        final UUID self = this.viewer.uuid();
        for (int i = 0; i < sources.length; ++i) {
            final WaypointState state = sources[i].state();
            if (!all && state == this.states[i]) {
                continue;
            }
            this.states[i] = state;
            if (!sources[i].uuid.equals(self)) {
                this.update(i, state);
            }
        }
        this.viewer.sent();
    }

    /** 名單改變後，依 UUID 保留原本的連線。玩家重新登入時是另一個實體，用戶端仍視為同一個。 */
    private void realign(final WaypointSource[] next) {
        final Map<UUID, Link> previous = new HashMap<>(this.linked * 2);
        if (this.linked != 0) {
            for (int i = 0; i < this.links.length; ++i) {
                if (this.links[i] != null) {
                    previous.put(this.sources[i].uuid, this.links[i]);
                }
            }
        }
        final Link[] links = new Link[next.length];
        if (!previous.isEmpty()) {
            for (int i = 0; i < next.length; ++i) {
                links[i] = previous.remove(next[i].uuid);
            }
            for (final UUID gone : previous.keySet()) {
                this.viewer.send(ClientboundTrackedWaypointPacket.removeWaypoint(gone));
                --this.linked;
            }
        }
        this.sources = next;
        this.states = new WaypointState[next.length];
        this.links = links;
    }

    private void update(final int index, final WaypointState state) {
        final Link link = this.links[index];
        if (state == null || this.ignores(state)) {
            if (link != null) {
                this.links[index] = null;
                --this.linked;
                this.viewer.send(ClientboundTrackedWaypointPacket.removeWaypoint(this.sources[index].uuid));
            }
            return;
        }
        if (link != null && WaypointState.sameIcon(link.icon, state.icon) && this.refresh(link, state)) {
            return;
        }
        if (link == null) {
            ++this.linked;
        }
        this.links[index] = this.connect(state);
    }

    /** 和 {@link WaypointTransmitter#doesSourceIgnoreReceiver} 相同。 */
    private boolean ignores(final WaypointState state) {
        final Viewer viewer = this.viewer;
        if (!viewer.canSee(state.uuid, state.visibleByDefault)) {
            return true;
        }
        if (viewer.spectator()) {
            return false;
        }
        if (state.spectator || viewer.isRiding(state.uuid)) {
            return true;
        }
        final double dx = state.x - viewer.x();
        final double dy = state.y - viewer.y();
        final double dz = state.z - viewer.z();
        return dx * dx + dy * dy + dz * dz >= Mth.square(Math.min(state.range, viewer.range()));
    }

    private Link connect(final WaypointState state) {
        final Link link;
        if (this.isReallyFar(state)) {
            link = new Link(state.icon, AZIMUTH);
            link.angle = this.angle(state);
            this.viewer.send(ClientboundTrackedWaypointPacket.addWaypointAzimuth(state.uuid, state.icon, link.angle));
        } else if (!this.viewer.hasChunk(state.chunk)) {
            link = new Link(state.icon, CHUNK);
            link.chunk = state.chunk;
            this.viewer.send(ClientboundTrackedWaypointPacket.addWaypointChunk(state.uuid, state.icon, link.chunk));
        } else {
            link = new Link(state.icon, BLOCK);
            link.block = state.block;
            this.viewer.send(state.trackBlockPacket());
        }
        return link;
    }

    /** @return 目前的顯示方式不再適用，要重新建立時是 false */
    private boolean refresh(final Link link, final WaypointState state) {
        switch (link.type) {
            case BLOCK -> {
                final int distance = state.block.distManhattan(link.block);
                if (distance > 1) {
                    return false;
                }
                if (distance > 0) {
                    link.block = state.block;
                    this.viewer.send(state.updateBlockPacket());
                }
            }
            case CHUNK -> {
                final int distance = state.chunk.getChessboardDistance(link.chunk);
                if (distance > 1 || this.viewer.hasChunk(link.chunk)) {
                    return false;
                }
                if (distance > 0) {
                    link.chunk = state.chunk;
                    this.viewer.send(ClientboundTrackedWaypointPacket.updateWaypointChunk(state.uuid, state.icon, link.chunk));
                }
            }
            default -> {
                if (this.viewer.hasChunk(state.chunk) || !this.isReallyFar(state)) {
                    return false;
                }
                final float angle = this.angle(state);
                if (Mth.abs(angle - link.angle) > ANGLE_STEP) {
                    link.angle = angle;
                    this.viewer.send(ClientboundTrackedWaypointPacket.updateWaypointAzimuth(state.uuid, state.icon, angle));
                }
            }
        }
        return true;
    }

    /** 和 {@code Entity.distanceTo} 相同，用 float 計算。 */
    private boolean isReallyFar(final WaypointState state) {
        final float dx = (float)(state.x - this.viewer.x());
        final float dy = (float)(state.y - this.viewer.y());
        final float dz = (float)(state.z - this.viewer.z());
        return Mth.sqrt(dx * dx + dy * dy + dz * dz) > (float)WaypointTransmitter.REALLY_FAR_DISTANCE;
    }

    /** 從發送者指向接收者的向量，順時針轉 90 度後的角度。 */
    private float angle(final WaypointState state) {
        final double dx = this.viewer.x() - state.x;
        final double dz = this.viewer.z() - state.z;
        return (float)Mth.atan2(dx, -dz);
    }
}
