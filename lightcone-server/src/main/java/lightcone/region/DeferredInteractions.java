package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * 玩家挖放方塊時，位置周圍還不屬於目前區域的話，等區域合併後再依原本的順序處理。
 *
 * <p>等到之後放回玩家自己的封包佇列，所以處理與出錯的方式都和一般封包相同；還不能處理的會再次回到這裡等待。只由擁有玩家的
 * 執行緒使用。玩家在等待時離開那裡的話，照一般的距離檢查拒絕。
 */
public final class DeferredInteractions {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int REACH_CHUNKS = 8;

    /** 和伺服器的接點，測試時替換。 */
    interface Host {

        boolean inRange(BlockPos pos);

        boolean canInteract(BlockPos pos);

        /** 區域合併，或等太久而放棄時，在玩家的執行緒執行 {@code release}。 */
        void whenMerged(BlockPos pos, Runnable release);

        void reschedule(Packet<ServerGamePacketListener> packet);
    }

    private final Host host;
    private List<Packet<ServerGamePacketListener>> waiting = new ArrayList<>();

    public DeferredInteractions(final ServerPlayer player) {
        this(new PlayerHost(player));
    }

    DeferredInteractions(final Host host) {
        this.host = host;
    }

    public static boolean canInteract(final ServerLevel level, final BlockPos pos) {
        return TickThread.isTickThreadFor(level, pos.getX() >> 4, pos.getZ() >> 4, BoundaryUpdates.reachableChunks(level, REACH_CHUNKS));
    }

    /** @return 已經排隊，呼叫端要直接結束；之後會重新收到同一個封包 */
    public boolean defer(final BlockPos pos, final Packet<ServerGamePacketListener> packet) {
        if (!this.host.inRange(pos) || this.waiting.isEmpty() && this.host.canInteract(pos)) {
            return false;
        }
        this.waiting.add(packet);
        if (this.waiting.size() == 1) {
            this.host.whenMerged(pos, this::release);
        }
        return true;
    }

    private void release() {
        final List<Packet<ServerGamePacketListener>> packets = this.waiting;
        this.waiting = new ArrayList<>();
        try {
            packets.forEach(this.host::reschedule);
        } catch (final Exception ex) {
            // 這裡丟出去會停掉整個區域，放棄這位玩家剩下的操作就好
            LOGGER.error("無法重新處理玩家等待中的操作，已放棄", ex);
        }
    }

    private record PlayerHost(ServerPlayer player) implements Host {

        @Override
        public boolean inRange(final BlockPos pos) {
            return this.player.isWithinBlockInteractionRange(pos, 1.0);
        }

        @Override
        public boolean canInteract(final BlockPos pos) {
            return DeferredInteractions.canInteract(this.player.level(), pos);
        }

        @Override
        public void whenMerged(final BlockPos pos, final Runnable release) {
            final ServerLevel level = this.player.level();
            final Consumer<ServerPlayer> action = ignored -> release.run();
            final Runnable merged = () -> {
                // 玩家可能已經傳送到別的區域，交還給他自己的執行緒
                if (TickThread.isTickThreadFor(this.player)) {
                    release.run();
                } else {
                    this.player.lightcone$inbox.offer(action);
                }
            };
            BoundaryUpdates.defer(level, pos, BoundaryUpdates.reachableChunks(level, REACH_CHUNKS) << 4, merged, merged);
        }

        @Override
        public void reschedule(final Packet<ServerGamePacketListener> packet) {
            if (!this.player.hasDisconnected()) {
                this.player.getBukkitEntity().schedulePacket(this.player.connection, packet);
            }
        }
    }
}
