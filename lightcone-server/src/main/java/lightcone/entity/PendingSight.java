package lightcone.entity;

import io.papermc.paper.threadedregions.RegionizedWorldData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.phys.AABB;

/**
 * 一個生物省下的「逐一檢查附近村民視線」，連有哪些村民都還沒查。
 *
 * <p>從省略到生物選完行為為止，只有外掛能移動村民，所以在執行外掛或真的查到視線之前補查，得到的村民與位置
 * 都和當時相同。選完行為之後不會再用到視線，直接丟棄。生物在途中被外掛移除時，仍會選完這一輪。
 */
public final class PendingSight {

    private final RegionizedWorldData owner;
    private final ServerLevel level;
    private final TargetingConditions conditions;
    private final Mob mob;
    private final AABB area;

    private PendingSight(final RegionizedWorldData owner, final ServerLevel level, final TargetingConditions conditions, final Mob mob, final AABB area) {
        this.owner = owner;
        this.level = level;
        this.conditions = conditions;
        this.mob = mob;
        this.area = area;
    }

    public static void defer(final ServerLevel level, final TargetingConditions conditions, final Mob mob, final AABB area) {
        final RegionizedWorldData owner = level.getCurrentWorldData();
        final PendingSight pending = new PendingSight(owner, level, conditions, mob, area);
        owner.lightcone$pendingSight = pending;
        mob.getSensing().lightcone$pending = pending;
    }

    /** 查出村民，逐一記下此刻的位置。 */
    public void resolve() {
        this.drop();
        for (final Villager villager : this.level.getEntitiesOfClass(Villager.class, this.area, villager -> true)) {
            if (this.conditions.lightcone$testWithoutSight(this.level, this.mob, villager)) {
                this.conditions.lightcone$skipSight(this.mob, villager);
            }
        }
    }

    public void drop() {
        this.mob.getSensing().lightcone$pending = null;
        if (this.owner.lightcone$pendingSight == this) {
            this.owner.lightcone$pendingSight = null;
        }
    }
}
