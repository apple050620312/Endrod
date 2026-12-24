package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;

/**
 * 生物自己的動作開始之前先取得外掛權杖，保留到牠的 tick 結束。
 *
 * <p>藥水效果是一項接一項處理，每一項都可能執行外掛的程式碼。做到一半才等待的話，別的外掛會在中間改掉同一份清單，
 * 或把牠搬到別的區域，剩下的部分就不能再做了。
 */
public final class MobHold {

    private static final ActionHold.Events EFFECT_EVENTS = ActionHold.events(EntityPotionEffectEvent.getHandlerList());
    private static final ActionHold.Events REMOVAL_EVENTS = ActionHold.events(
        EntityRemoveEvent.getHandlerList(), EntityPotionEffectEvent.getHandlerList(), EntityDismountEvent.getHandlerList(),
        VehicleExitEvent.getHandlerList(), EntityUnleashEvent.getHandlerList()
    );

    private MobHold() {}

    /** 讀取或改變藥水效果之前呼叫。@return 等待期間牠不在了，或換到別的區域，不可以再改牠的效果 */
    public static boolean lostBeforeEffects(final LivingEntity entity) {
        return ActionHold.beforeAction(EFFECT_EVENTS) && isLost(entity);
    }

    /** 從世界移除之前呼叫。@return 等待過，要重新判斷還要不要移除 */
    public static boolean waitedBeforeRemoval(final LivingEntity entity) {
        // 移除時效果可能生出生物、放置方塊或爆炸，事件列不完
        return ActionHold.beforeAction(entity.getActiveEffects().isEmpty() ? REMOVAL_EVENTS : ActionHold.ANY);
    }

    /** 等待之後呼叫：牠不在了，或換到別的區域。 */
    public static boolean isLost(final Entity entity) {
        return entity.isRemoved() || !TickThread.isTickThreadFor(entity);
    }
}
