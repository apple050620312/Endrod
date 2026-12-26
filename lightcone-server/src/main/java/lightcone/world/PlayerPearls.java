package lightcone.world;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lightcone.schedule.NextTick;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.storage.ValueOutput;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** 一位玩家丟出、還在飛行的終界珍珠。登記與取消登記可以在任何執行緒。 */
public final class PlayerPearls {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final Set<PearlRecord> pearls = ConcurrentHashMap.newKeySet();
    private @Nullable List<CompoundTag> taken; // 登出後固定不變

    public void add(final PearlRecord pearl) {
        if (pearl.state() == PearlRecord.State.FLYING && pearl.pearl().level().lightcone$settings.pearlsFollowOwner) {
            this.pearls.add(pearl);
        }
    }

    public void remove(final PearlRecord pearl) {
        this.pearls.remove(pearl);
    }

    public Set<ThrownEnderpearl> entities() {
        final Set<ThrownEnderpearl> ret = new HashSet<>();
        for (final PearlRecord record : this.pearls) {
            ret.add(record.pearl());
        }
        return ret;
    }

    /** @param waiting 存檔裡還沒還原的珍珠，原樣寫回 */
    public void save(final ValueOutput output, final List<CompoundTag> waiting) {
        final List<CompoundTag> tags = new ArrayList<>();
        if (this.taken != null) {
            tags.addAll(this.taken);
        } else {
            for (final PearlRecord record : this.pearls) {
                if (!staysInWorld(record.pearl())) {
                    final CompoundTag tag = record.save();
                    if (tag != null && record.state() == PearlRecord.State.FLYING) {
                        tags.add(tag);
                    }
                }
            }
        }
        final Set<Object> written = new HashSet<>();
        for (final CompoundTag tag : tags) {
            written.add(tag.get(Entity.TAG_UUID));
        }
        for (final CompoundTag tag : waiting) {
            if (!written.contains(tag.get(Entity.TAG_UUID))) { // 還原到一半的珍珠已經登記在這裡
                tags.add(tag);
            }
        }
        if (!tags.isEmpty()) {
            final ValueOutput.TypedOutputList<CompoundTag> list = output.list(ServerPlayer.ENDER_PEARLS_TAG, CompoundTag.CODEC);
            tags.forEach(list::add);
        }
    }

    /** 登出或關閉伺服器、寫入玩家存檔之前呼叫。珍珠從世界移到玩家的存檔。 */
    public void takeAll() {
        if (this.taken != null) {
            return;
        }
        final List<CompoundTag> taken = new ArrayList<>();
        for (final PearlRecord record : this.pearls) {
            try {
                take(record, taken);
            } catch (final Throwable thr) {
                // 後面還要存檔，不可以因為一顆珍珠中斷
                LOGGER.error("無法把終界珍珠移到主人的存檔：{}", record.pearl().getUUID(), thr);
            }
        }
        this.taken = taken;
        this.pearls.clear();
    }

    private static void take(final PearlRecord record, final List<CompoundTag> into) {
        final ThrownEnderpearl pearl = record.pearl();
        if (staysInWorld(pearl)) {
            return;
        }
        final boolean owned = !pearl.hasNullCallback() && TickThread.isTickThreadFor(pearl); // 正在換世界的實體還不能移除
        if (owned) {
            final CompoundTag tag = record.save(); // 移除之後就不能編碼
            if (record.take() && tag != null) {
                into.add(tag);
            }
        } else if (record.take()) {
            // 取得之後才讀，之後就不會再有新的狀態需要保留
            final CompoundTag tag = record.save();
            if (tag != null) {
                into.add(tag);
            }
        }
        if (TickThread.isShutdownThread()) {
            return; // 區域都已經停止，實體不會存檔就夠了
        }
        if (owned) {
            removeTaken(pearl);
        } else {
            pearl.getBukkitEntity().taskScheduler.schedule((final Entity entity) -> removeTaken(entity), null, 1L);
        }
    }

    /** 只由擁有珍珠的執行緒呼叫。 */
    public static void removeTaken(final Entity pearl) {
        if (!pearl.isRemoved()) {
            pearl.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER, EntityRemoveEvent.Cause.PLAYER_QUIT);
        }
    }

    /** 登入時把存檔中的珍珠放回世界。 */
    public void spawn(final ServerLevel level, final ThrownEnderpearl pearl) {
        final PearlRecord record = pearl.lightcone$record();
        record.publish(true); // 還沒加入世界就再次登出時，仍然可以存檔
        this.add(record);
        final ChunkPos pos = pearl.chunkPosition();
        RegionizedServer.getInstance().taskQueue.queueOrExecuteTickTask(level, pos.x(), pos.z(), () -> this.place(level, pearl, record));
    }

    private void place(final ServerLevel level, final ThrownEnderpearl pearl, final PearlRecord record) {
        if (record.state() != PearlRecord.State.FLYING) {
            return;
        }
        final Entity existing = level.moonrise$getEntityLookup().lightcone$getMapped(pearl.getUUID());
        if (existing instanceof ThrownEnderpearl old && old.lightcone$record().state() == PearlRecord.State.TAKEN) {
            // 上次登出留下的實體還沒移除。UUID 相同，要等它離開世界才能加入
            final ChunkPos pos = pearl.chunkPosition();
            final Runnable retry = () -> RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(level, pos.x(), pos.z(), () -> this.place(level, pearl, record));
            final boolean scheduled = old.getBukkitEntity().taskScheduler.schedule((final Entity entity) -> {
                removeTaken(entity);
                retry.run();
            }, (final Entity retired) -> retry.run(), 1L);
            if (!scheduled) {
                NextTick.region(retry); // 正在離開世界，還沒離開完
            }
            return;
        }
        level.addFreshEntityWithPassengers(pearl);
        if (!pearl.hasNullCallback()) {
            ServerPlayer.placeEnderPearlTicket(level, pearl.chunkPosition());
        } else {
            // 世界裡已經有同一顆，或被外掛取消
            record.end();
            this.remove(record);
        }
    }

    private static boolean staysInWorld(final ThrownEnderpearl pearl) {
        return pearl.level().paperConfig().misc.legacyEnderPearlBehavior || !pearl.level().lightcone$settings.pearlsFollowOwner;
    }
}
