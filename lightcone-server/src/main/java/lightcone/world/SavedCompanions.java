package lightcone.world;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 玩家存檔中的載具與終界珍珠，登入時還沒放回世界的部分。
 *
 * <p>它們在玩家加入世界之後才還原。這之前玩家身上沒有它們，任何人存檔都會把原本的內容蓋掉，所以存檔時由這裡寫回。
 * 同一份內容不是在這裡就是在世界裡，不會兩邊都有。只由擁有玩家的執行緒使用。
 */
public final class SavedCompanions {

    public static final String VEHICLE_TAG = "RootVehicle";
    private static final String ENTITY_TAG = "Entity";
    private static final String ATTACH_TAG = "Attach";
    private static final String PASSENGERS_TAG = "Passengers";
    private static final String UUID_TAG = "UUID";
    private static final Logger LOGGER = LogUtils.getLogger();

    private @Nullable CompoundTag vehicle;
    private final List<CompoundTag> pearls;
    private int restoredPearls;
    private final List<Entity> joining = new ArrayList<>(); // 正在還原的載具與它的乘客

    private SavedCompanions(final @Nullable CompoundTag vehicle, final List<CompoundTag> pearls) {
        this.vehicle = vehicle;
        this.pearls = pearls;
    }

    /** @return {@code null} 代表存檔裡沒有載具，也沒有珍珠 */
    public static @Nullable SavedCompanions of(final CompoundTag data) {
        final CompoundTag vehicle = data.getCompound(VEHICLE_TAG).map(CompoundTag::copy).orElse(null);
        final List<CompoundTag> pearls = data.getListOrEmpty(ServerPlayer.ENDER_PEARLS_TAG).compoundStream().map(CompoundTag::copy).toList();
        return vehicle == null && pearls.isEmpty() ? null : new SavedCompanions(vehicle, pearls);
    }

    public boolean hasVehicle() {
        return this.vehicle != null;
    }

    /** @return 原本的載具還沒還原，已經寫回 */
    public boolean saveVehicle(final ValueOutput output) {
        if (this.vehicle == null) {
            return false;
        }
        output.store(VEHICLE_TAG, CompoundTag.CODEC, this.vehicle);
        return true;
    }

    /** 還沒還原的珍珠。 */
    public List<CompoundTag> pearls() {
        return this.pearls.subList(this.restoredPearls, this.pearls.size());
    }

    /** 依存檔順序的前幾顆珍珠已經還原，之後由玩家的珍珠清單負責存檔。 */
    public void restoredPearls(final int count) {
        this.restoredPearls = Math.min(count, this.pearls.size());
    }

    /** 載具或它的乘客即將加入世界。 */
    public void joining(final Entity entity) {
        this.joining.add(entity);
    }

    /** 還原載具。做到一半失敗時先移出已經加入世界的部分，和還沒加入的一起留到存檔，而不會變成兩份。 */
    public void restoreVehicle(final ServerPlayer player, final Runnable restore) {
        try {
            restore.run();
        } catch (final Throwable thrown) {
            this.withdraw(player);
            this.joining.clear();
            throw thrown;
        }
        this.vehicle = null;
        this.joining.clear();
    }

    /** 加入世界時會觸發事件，外掛可能已經拿走或放入物品，所以改存每個實體現在的內容。移不出來的留在世界裡，會跟著區塊存檔。 */
    private void withdraw(final ServerPlayer player) {
        if (this.joining.contains(player.getVehicle())) {
            player.unlinkVehicle();
        }
        this.joining.forEach(Entity::unlinkVehicle);
        final Map<UUID, Optional<CompoundTag>> withdrawn = new HashMap<>();
        for (final Entity entity : this.joining) {
            withdrawn.put(entity.getUUID(), Optional.ofNullable(withdraw(entity)));
        }
        this.vehicle = this.vehicle == null ? null : merge(this.vehicle, withdrawn);
    }

    /** @return 移出世界之前的內容；{@code null} 代表不可以再存一份：還在世界裡、外掛已經移除，或外掛設成不存檔 */
    private static @Nullable CompoundTag withdraw(final Entity entity) {
        if (entity.isRemoved()) {
            return null;
        }
        CompoundTag data = null;
        try {
            final TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
            if (entity.saveAsPassenger(output)) {
                data = output.buildResult();
            }
            entity.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER, EntityRemoveEvent.Cause.PLAYER_QUIT); // 不會掉出裡面的物品
        } catch (final Throwable thrown) {
            LOGGER.error("無法移出還原到一半的載具：{}", entity, thrown);
        }
        return entity.isRemoved() ? data : null;
    }

    /**
     * 把已經移出世界的實體換成現在的內容，還沒加入世界的維持原樣。
     *
     * @param withdrawn 加入過世界的實體；沒有內容代表不再存檔，牠還沒加入世界的乘客由上一層接手
     * @return {@code null} 代表沒有剩下的
     */
    static @Nullable CompoundTag merge(final CompoundTag saved, final Map<UUID, Optional<CompoundTag>> withdrawn) {
        final List<CompoundTag> roots = mergeEntity(saved.getCompoundOrEmpty(ENTITY_TAG), withdrawn);
        if (roots.isEmpty()) {
            return null;
        }
        final CompoundTag root = roots.getFirst();
        addPassengers(root, roots.subList(1, roots.size()));
        final CompoundTag ret = saved.copy();
        ret.put(ENTITY_TAG, root);
        final UUID attach = saved.read(ATTACH_TAG, UUIDUtil.CODEC).orElse(null);
        final UUID rootId = root.read(UUID_TAG, UUIDUtil.CODEC).orElse(null);
        if (attach != null && rootId != null && !contains(root, attach)) {
            ret.store(ATTACH_TAG, UUIDUtil.CODEC, rootId); // 找不到要騎的對象時，下次登入會丟掉整組載具
        }
        return ret;
    }

    private static List<CompoundTag> mergeEntity(final CompoundTag saved, final Map<UUID, Optional<CompoundTag>> withdrawn) {
        final List<CompoundTag> passengers = new ArrayList<>();
        for (final CompoundTag passenger : saved.getListOrEmpty(PASSENGERS_TAG).compoundStream().toList()) {
            passengers.addAll(mergeEntity(passenger, withdrawn));
        }
        final UUID id = saved.read(UUID_TAG, UUIDUtil.CODEC).orElse(null);
        final Optional<CompoundTag> now = id == null ? null : withdrawn.get(id);
        if (now != null && now.isEmpty()) {
            return passengers;
        }
        final CompoundTag ret = now == null ? saved.copy() : now.get().copy();
        ret.remove(PASSENGERS_TAG);
        addPassengers(ret, passengers);
        return List.of(ret);
    }

    private static void addPassengers(final CompoundTag vehicle, final List<CompoundTag> passengers) {
        if (!passengers.isEmpty()) {
            final ListTag list = vehicle.getListOrEmpty(PASSENGERS_TAG).copy();
            list.addAll(passengers);
            vehicle.put(PASSENGERS_TAG, list);
        }
    }

    private static boolean contains(final CompoundTag entity, final UUID id) {
        return id.equals(entity.read(UUID_TAG, UUIDUtil.CODEC).orElse(null))
            || entity.getListOrEmpty(PASSENGERS_TAG).compoundStream().anyMatch(passenger -> contains(passenger, id));
    }

    /**
     * 玩家存檔寫的是還沒還原的載具時，他現在騎的不會跟著他存檔，要由區塊存檔。
     *
     * @param vehicle 有玩家乘坐的最下層載具
     */
    public static boolean isLeftToChunk(final Entity vehicle) {
        if (!vehicle.isVehicle() || vehicle.isPassenger() || vehicle.isRemoved()) {
            return false;
        }
        boolean waiting = false;
        for (final Entity passenger : vehicle.getIndirectPassengers()) {
            if (passenger instanceof final ServerPlayer player) {
                final SavedCompanions companions = player.lightcone$companions;
                if (companions == null || !companions.hasVehicle() || companions.joining.contains(vehicle)) {
                    return false;
                }
                waiting = true;
            }
        }
        return waiting;
    }
}
