package lightcone.world;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * 線段有沒有打到盒子。判斷和 {@code AABB.clip} 相同，只是不包成 Optional。
 */
public final class TravelClips {

    private TravelClips() {}

    /** 打到時回傳交點，沒打到時是 null。交點座標和 {@code AABB.clip} 相同。 */
    public static @Nullable Vec3 hit(
        final double minX,
        final double minY,
        final double minZ,
        final double maxX,
        final double maxY,
        final double maxZ,
        final Vec3 from,
        final Vec3 to
    ) {
        final double[] scale = {1.0};
        final double dx = to.x - from.x;
        final double dy = to.y - from.y;
        final double dz = to.z - from.z;
        final Direction direction = AABB.getDirection(minX, minY, minZ, maxX, maxY, maxZ, from, scale, null, dx, dy, dz);
        if (direction == null) {
            return null;
        }
        final double hitScale = scale[0];
        return from.add(hitScale * dx, hitScale * dy, hitScale * dz);
    }
}
