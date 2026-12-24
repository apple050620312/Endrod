package lightcone.world;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.ValueOutput;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 玩家存檔中的載具與終界珍珠，登入時還沒放回世界的部分。
 *
 * <p>它們在玩家加入世界之後才還原。這之前玩家身上沒有它們，任何人存檔都會把原本的內容蓋掉，所以存檔時由這裡原樣寫回。
 * 同一份內容不是在這裡就是在世界裡，不會兩邊都有。只由擁有玩家的執行緒使用。
 */
public final class SavedCompanions {

    public static final String VEHICLE_TAG = "RootVehicle";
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

    /** @return 原本的載具還沒還原，已經原樣寫回 */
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

    /** 還原載具。做到一半失敗時先移出已經加入世界的部分，存檔才能保留原本的內容，而不會變成兩份。 */
    public void restoreVehicle(final ServerPlayer player, final Runnable restore) {
        try {
            restore.run();
        } catch (final Throwable thrown) {
            if (!this.withdraw(player)) {
                this.vehicle = null; // 還留在世界裡，會跟著區塊存檔
            }
            this.joining.clear();
            throw thrown;
        }
        this.vehicle = null;
        this.joining.clear();
    }

    /** @return 全部都已經不在世界裡 */
    private boolean withdraw(final ServerPlayer player) {
        if (this.joining.contains(player.getVehicle())) {
            player.unlinkVehicle();
        }
        this.joining.forEach(Entity::unlinkVehicle);
        boolean gone = true;
        for (final Entity entity : this.joining) {
            try {
                entity.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER, EntityRemoveEvent.Cause.PLAYER_QUIT); // 不會掉出裡面的物品
            } catch (final Throwable thrown) {
                LOGGER.error("無法移出還原到一半的載具：{}", entity, thrown);
            }
            gone &= entity.isRemoved();
        }
        return gone;
    }
}
