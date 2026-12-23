package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import org.junit.jupiter.api.Test;

class DeferredInteractionsTest {

    private static final BlockPos POS = new BlockPos(1, 2, 3);

    private static final class FakeHost implements DeferredInteractions.Host {

        final Queue<Runnable> merges = new ArrayDeque<>();
        final List<Packet<ServerGamePacketListener>> sent = new ArrayList<>();
        boolean owned;
        boolean failing;

        @Override
        public boolean inRange(final BlockPos pos) {
            return pos.equals(POS);
        }

        @Override
        public boolean canInteract(final BlockPos pos) {
            return this.owned;
        }

        @Override
        public void whenMerged(final BlockPos pos, final Runnable release) {
            this.merges.add(release);
        }

        @Override
        public void reschedule(final Packet<ServerGamePacketListener> packet) {
            if (this.failing) {
                throw new IllegalStateException("測試");
            }
            this.sent.add(packet);
        }
    }

    private static Packet<ServerGamePacketListener> packet(final int id) {
        return new ServerboundChunkBatchReceivedPacket(id);
    }

    @Test
    void 屬於自己或距離太遠時當場處理() {
        final FakeHost host = new FakeHost();
        final DeferredInteractions waiting = new DeferredInteractions(host);
        assertFalse(waiting.defer(POS.above(), packet(1)));
        host.owned = true;
        assertFalse(waiting.defer(POS, packet(2)));
        assertTrue(host.merges.isEmpty());
    }

    @Test
    void 等到合併後依序放回而且只放一次() {
        final FakeHost host = new FakeHost();
        final DeferredInteractions waiting = new DeferredInteractions(host);
        final List<Packet<ServerGamePacketListener>> packets = List.of(packet(1), packet(2), packet(3));
        assertTrue(waiting.defer(POS, packets.get(0)));
        host.owned = true;
        // 前面還有人在等，後來的不可以插隊
        assertTrue(waiting.defer(POS, packets.get(1)));
        assertTrue(waiting.defer(POS, packets.get(2)));
        assertEquals(1, host.merges.size());
        host.merges.remove().run();
        assertEquals(packets, host.sent);
        assertFalse(waiting.defer(POS, packets.get(0)));
    }

    @Test
    void 放回時丟出例外後仍可以繼續使用() {
        final FakeHost host = new FakeHost();
        final DeferredInteractions waiting = new DeferredInteractions(host);
        waiting.defer(POS, packet(1));
        waiting.defer(POS, packet(2));
        host.failing = true;
        host.merges.remove().run();
        host.failing = false;
        final Packet<ServerGamePacketListener> next = packet(3);
        assertTrue(waiting.defer(POS, next));
        host.merges.remove().run();
        assertEquals(List.of(next), host.sent);
    }
}
