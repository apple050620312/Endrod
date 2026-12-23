package lightcone.tracker;

import io.netty.channel.ChannelFutureListener;
import java.util.Arrays;
import net.minecraft.network.protocol.Packet;
import org.jspecify.annotations.Nullable;

/**
 * 一個連線在實體追蹤期間收集的封包，結束時一次交給網路執行緒。
 *
 * <p>逐一送出時，每個封包都要喚醒網路執行緒並各自 flush，成本遠高於封包內容的計算。只有建立者可以加入，
 * 其他執行緒的封包照原本的方式直接送出。交出後不再修改，也不重複使用。
 */
public final class PacketBatch {

    private final Thread owner = Thread.currentThread();
    private Packet<?>[] packets = new Packet<?>[64];
    private @Nullable ChannelFutureListener @Nullable [] listeners;
    private int size;

    /** 目前執行緒是不是建立者。只有建立者可以加入與交出。 */
    public boolean isOwner() {
        return Thread.currentThread() == this.owner;
    }

    /** 回傳 {@code false} 代表呼叫者不是建立者，要自行送出。 */
    public boolean add(final Packet<?> packet, final @Nullable ChannelFutureListener listener) {
        if (!this.isOwner()) {
            return false;
        }
        final int index = this.size;
        if (index == this.packets.length) {
            this.packets = Arrays.copyOf(this.packets, index * 2);
        }
        this.packets[index] = packet;
        if (listener != null || this.listeners != null) {
            if (this.listeners == null) {
                this.listeners = new ChannelFutureListener[this.packets.length];
            } else if (index == this.listeners.length) {
                this.listeners = Arrays.copyOf(this.listeners, this.packets.length);
            }
            this.listeners[index] = listener;
        }
        this.size = index + 1;
        return true;
    }

    public int size() {
        return this.size;
    }

    public Packet<?> packet(final int index) {
        return this.packets[index];
    }

    public @Nullable ChannelFutureListener listener(final int index) {
        return this.listeners == null ? null : this.listeners[index];
    }

    /** 有封包還沒準備好、要附帶其他封包或要求完成通知時，必須逐一送出，否則會漏掉這些處理。 */
    public boolean needsSeparateSends() {
        for (int i = 0; i < this.size; ++i) {
            final Packet<?> packet = this.packets[i];
            if (!packet.isReady() || packet.hasFinishListener() || packet.getExtraPackets() != null && !packet.getExtraPackets().isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
