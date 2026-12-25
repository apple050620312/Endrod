package lightcone.event;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityPathfindEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.destroystokyo.paper.event.entity.ExperienceOrbMergeEvent;
import com.destroystokyo.paper.event.entity.PlayerNaturallySpawnCreaturesEvent;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.event.weather.LightningStrikeEvent;

/**
 * 生怪與加入世界的事件。沒有外掛監聽時不建立事件，結果和觸發後沒有人取消相同。
 *
 * <p>{@code PreSpawnerSpawnEvent} 與 {@code PhantomPreSpawnEvent} 沒有自己的處理函式清單，和 {@code PreCreatureSpawnEvent} 共用。
 * {@code CreatureSpawnEvent}、{@code ItemSpawnEvent} 與 {@code ProjectileLaunchEvent} 也沒有自己的清單，和 {@code EntitySpawnEvent} 共用。
 */
public final class SpawnEvents {

    private SpawnEvents() {}

    private static boolean heard(final org.bukkit.event.HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    /** 有外掛監聽生怪前的事件。每次生怪嘗試都會呼叫，只讀處理函式清單的長度。 */
    public static boolean preCreatureHeard() {
        return heard(PreCreatureSpawnEvent.getHandlerList());
    }

    /** 有外掛監聽實體加入世界前的生成事件。生物、物品與投射物都走這一份清單。 */
    public static boolean entitySpawnHeard() {
        return heard(EntitySpawnEvent.getHandlerList());
    }

    /** 有外掛監聽載具生成。 */
    public static boolean vehicleCreateHeard() {
        return heard(VehicleCreateEvent.getHandlerList());
    }

    /** 有外掛監聽閃電落下。 */
    public static boolean lightningStrikeHeard() {
        return heard(LightningStrikeEvent.getHandlerList());
    }

    /** 有外掛監聽實體已經加入世界。這個事件不能取消。 */
    public static boolean addToWorldHeard() {
        return heard(EntityAddToWorldEvent.getHandlerList());
    }

    /** 有外掛監聽實體離開世界。這個事件不能取消。 */
    public static boolean removeFromWorldHeard() {
        return heard(EntityRemoveFromWorldEvent.getHandlerList());
    }

    /** 有外掛監聽生物開始找路。沒有人監聽時視為沒有取消。 */
    public static boolean pathfindHeard() {
        return heard(EntityPathfindEvent.getHandlerList());
    }

    /** 有外掛監聽經驗球合併。沒有人監聽時視為沒有取消。 */
    public static boolean orbMergeHeard() {
        return heard(ExperienceOrbMergeEvent.getHandlerList());
    }

    /** 有外掛監聽玩家周圍的自然生怪範圍。沒有人監聽時，半徑維持原本算出來的值。 */
    public static boolean naturallySpawnHeard() {
        return heard(PlayerNaturallySpawnCreaturesEvent.getHandlerList());
    }

    /** 有外掛監聽物品消失。沒有人監聽時視為沒有取消。 */
    public static boolean itemDespawnHeard() {
        return heard(ItemDespawnEvent.getHandlerList());
    }

    /** 有外掛監聽物品合併。沒有人監聽時視為沒有取消。 */
    public static boolean itemMergeHeard() {
        return heard(ItemMergeEvent.getHandlerList());
    }
}
