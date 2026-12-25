package lightcone.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * 實體有沒有碰到這一格的液體。
 *
 * <p>空液體不算碰到。有液體時，盒子的範圍和 {@code Fluid.getAABB} 相同：從方塊角落到高度。結果和先建立盒子再檢查相同。
 */
public final class FluidCollisions {

    private FluidCollisions() {}

    /** 這段移動有沒有碰到這一格的液體。 */
    public static boolean collided(
        final Entity entity,
        final FluidState fluidState,
        final BlockPos blockPos,
        final Vec3 from,
        final Vec3 to
    ) {
        if (fluidState.isEmpty()) {
            return false;
        }
        final float height = fluidState.getHeight(entity.level(), blockPos);
        final double x = blockPos.getX();
        final double y = blockPos.getY();
        final double z = blockPos.getZ();
        return entity.collidedWithShapeMovingFrom(from, to, x, y, z, x + 1.0, y + height, z + 1.0);
    }
}
