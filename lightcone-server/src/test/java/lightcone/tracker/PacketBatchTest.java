package lightcone.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.channel.ChannelFutureListener;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import org.junit.jupiter.api.Test;

class PacketBatchTest {

    private record TestPacket(boolean isReady, boolean hasFinishListener, List<Packet<?>> getExtraPackets) implements Packet<PacketListener> {
        TestPacket() {
            this(true, false, null);
        }

        @Override
        public PacketType<? extends Packet<PacketListener>> type() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void handle(final PacketListener listener) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void 容量增加時保留順序與監聽者() {
        final PacketBatch batch = new PacketBatch();
        final List<Packet<?>> packets = new ArrayList<>();
        final ChannelFutureListener listener = future -> {};
        for (int i = 0; i < 1000; ++i) {
            final Packet<?> packet = new TestPacket(true, false, new ArrayList<>());
            packets.add(packet);
            assertTrue(batch.add(packet, i == 70 || i == 999 ? listener : null));
        }
        assertEquals(1000, batch.size());
        for (int i = 0; i < 1000; ++i) {
            assertSame(packets.get(i), batch.packet(i));
            if (i == 70 || i == 999) {
                assertSame(listener, batch.listener(i));
            } else {
                assertNull(batch.listener(i));
            }
        }
        assertFalse(batch.needsSeparateSends());
    }

    @Test
    void 不接受其他執行緒的封包() {
        final PacketBatch batch = new PacketBatch();
        assertFalse(CompletableFuture.supplyAsync(() -> batch.add(new TestPacket(), null)).join());
        assertEquals(0, batch.size());
    }

    @Test
    void 需要特別處理的封包要逐一送出() {
        for (final TestPacket special : List.of(new TestPacket(false, false, null), new TestPacket(true, true, null), new TestPacket(true, false, List.of(new TestPacket())))) {
            final PacketBatch batch = new PacketBatch();
            batch.add(new TestPacket(), null);
            assertFalse(batch.needsSeparateSends());
            batch.add(special, null);
            assertTrue(batch.needsSeparateSends());
        }
    }
}
