package lightcone.network;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.entity.projectile.ShulkerBullet;

/** 定期同步時，哪些實體需要單獨的速度封包。其他實體的畫面由位置封包決定，用戶端用不到速度。 */
public final class VelocityFilter {

    private VelocityFilter() {}

    /**
     * 可能在平行的實體追蹤裡呼叫，只看實體的種類。
     *
     * @param sentPosition 這次同步有送出位置
     */
    public static boolean needed(final Entity entity, final boolean sentPosition) {
        return switch (entity) {
            case final ItemEntity item -> sentPosition;
            case final EyeOfEnder eye -> true; // 飛行方向由伺服器決定
            case final ShulkerBullet bullet -> true; // 隨機轉向
            case final Squid squid -> true; // 身體的角度照速度算
            case final EnderDragon dragon -> true; // 拍翅膀的速度照速度算
            default -> false;
        };
    }
}
