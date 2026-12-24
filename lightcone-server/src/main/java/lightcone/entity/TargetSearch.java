package lightcone.entity;

import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/** 找攻擊目標時的查詢。 */
public final class TargetSearch {

    /** 村民對玩家的評價不高於這個值時，鐵巨人會攻擊玩家。 */
    public static final int ATTACK_REPUTATION = -100;

    private TargetSearch() {}

    /**
     * 鐵巨人保護村莊時，會影響結果的村民：至少對一名玩家的評價低到要攻擊（外掛的類別一律交給原本的迴圈判斷），而且鐵巨人看得到。
     * 其他村民在原本的迴圈裡不會改變目標，附近沒有玩家時更是全部都不會，只記下原本會在此刻檢查視線。
     */
    public static List<Villager> villagersHating(
        final List<Player> players, final ServerLevel level, final TargetingConditions conditions, final IronGolem golem, final AABB area
    ) {
        List<Villager> found = List.of();
        if (!players.isEmpty()) {
            found = level.getEntitiesOfClass(Villager.class, area, villager -> !PathPass.isVanilla(villager) || hatesAny(villager, players));
            found.removeIf(villager -> !conditions.test(level, golem, villager));
        }
        PendingSight.defer(level, conditions, golem, area);
        return found;
    }

    private static boolean hatesAny(final Villager villager, final List<Player> players) {
        for (final Player player : players) {
            if (villager.getPlayerReputation(player) <= ATTACK_REPUTATION) {
                return true;
            }
        }
        return false;
    }
}
