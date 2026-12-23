package lightcone.world;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.DynamicOps;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 一顆飛行中的終界珍珠。珍珠和主人可能在不同區域，靠這份紀錄交接。
 *
 * <p>珍珠所在的區域每個 tick 公布目前狀態，主人存檔時只讀公布的內容。登出帶走珍珠與珍珠命中，
 * 只有先改變 {@link State} 的一方成立，所以不會變成兩顆，也不會兩邊都沒有。
 * 換世界時珍珠會換成新的實體，但沿用同一份紀錄。
 */
public final class PearlRecord {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 位置與速度每個 tick 公布。其他欄位很少改變，隔一段時間才完整編碼一次。 */
    private static final int FULL_INTERVAL = 20;

    public enum State {
        FLYING,
        /** 已經寫進主人的存檔，世界裡的實體要移除。 */
        TAKEN,
        /** 已經命中或消失，不可以再存檔。 */
        ENDED
    }

    private record Snapshot(CompoundTag data, ResourceKey<Level> dimension, Vec3 position, Vec3 movement, Vec2 rotation) {
        private CompoundTag build() {
            final CompoundTag ret = this.data.copy();
            final DynamicOps<Tag> ops = NbtOps.INSTANCE;
            ret.store("Pos", Vec3.CODEC, ops, this.position);
            ret.store("Motion", Vec3.CODEC, ops, this.movement);
            ret.store("Rotation", Vec2.CODEC, ops, this.rotation);
            ret.store("ender_pearl_dimension", Level.RESOURCE_KEY_CODEC, ops, this.dimension);
            return ret;
        }
    }

    private final AtomicReference<State> state = new AtomicReference<>(State.FLYING);
    private volatile ThrownEnderpearl pearl;
    private volatile @Nullable Snapshot snapshot;
    private int untilFull; // 只由珍珠所在的執行緒讀寫

    public PearlRecord(final ThrownEnderpearl pearl) {
        this.pearl = pearl;
    }

    public ThrownEnderpearl pearl() {
        return this.pearl;
    }

    public void setPearl(final ThrownEnderpearl pearl) {
        this.pearl = pearl;
    }

    public State state() {
        return this.state.get();
    }

    /** 珍珠命中或消失時呼叫。回傳 {@code false} 表示已經被主人帶走，不可以再產生效果。 */
    public boolean end() {
        return this.state.compareAndSet(State.FLYING, State.ENDED);
    }

    /** 主人登出時呼叫。回傳 {@code false} 表示珍珠已經命中或消失。 */
    public boolean take() {
        return this.state.compareAndSet(State.FLYING, State.TAKEN);
    }

    /** 只由擁有珍珠的執行緒呼叫。 */
    public void publish(final boolean full) {
        final ThrownEnderpearl pearl = this.pearl;
        final Snapshot last = this.snapshot;
        final CompoundTag data;
        if (full || last == null || --this.untilFull <= 0) {
            this.untilFull = FULL_INTERVAL;
            try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(pearl.problemPath(), LOGGER)) {
                final TagValueOutput output = TagValueOutput.createWithContext(reporter, pearl.registryAccess());
                if (!pearl.save(output)) {
                    this.snapshot = null; // 外掛設定成不存檔的珍珠
                    return;
                }
                data = output.buildResult();
            }
        } else {
            data = last.data();
        }
        this.snapshot = new Snapshot(data, pearl.level().dimension(), pearl.position(), pearl.getDeltaMovement(), new Vec2(pearl.getYRot(), pearl.getXRot()));
    }

    /** 要寫進主人存檔的內容。在珍珠所在的執行緒上會先更新，否則使用最近一次公布的狀態。 */
    public @Nullable CompoundTag save() {
        final ThrownEnderpearl pearl = this.pearl;
        if (!pearl.hasNullCallback() && !pearl.isRemoved() && TickThread.isTickThreadFor(pearl)) {
            this.publish(true);
        }
        final Snapshot snapshot = this.snapshot;
        return snapshot == null ? null : snapshot.build();
    }
}
