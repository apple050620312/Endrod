package lightcone.entity;

import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 移動中的碰撞盒有沒有碰到形狀。
 *
 * <p>判斷順序和 {@code AABB.collidedAlongVector} 相同：先看終點與起點是否在放大後的盒子裡，
 * 再看線段有沒有穿過。只問有沒有穿過，不建立交點。結果和原本相同。
 */
public final class ShapeCollisions {

    private ShapeCollisions() {}

    /** 這段移動有沒有碰到清單裡的任何一個盒子。 */
    public static boolean collidedAlongVector(final AABB box, final Vec3 vector, final List<AABB> aabbs) {
        final Vec3 from = box.getCenter();
        final Vec3 to = from.add(vector);
        final double halfX = box.getXsize() * 0.5 - 1.0E-7;
        final double halfY = box.getYsize() * 0.5 - 1.0E-7;
        final double halfZ = box.getZsize() * 0.5 - 1.0E-7;
        for (int i = 0, size = aabbs.size(); i < size; i++) {
            if (hits(from, to, aabbs.get(i), halfX, halfY, halfZ)) {
                return true;
            }
        }
        return false;
    }

    /** 這段移動有沒有碰到這一個盒子。 */
    public static boolean collidedAlongVector(final AABB box, final Vec3 vector, final AABB shapePart) {
        final Vec3 from = box.getCenter();
        final Vec3 to = from.add(vector);
        return hits(
            from,
            to,
            shapePart,
            box.getXsize() * 0.5 - 1.0E-7,
            box.getYsize() * 0.5 - 1.0E-7,
            box.getZsize() * 0.5 - 1.0E-7
        );
    }

    private static boolean hits(
        final Vec3 from,
        final Vec3 to,
        final AABB shapePart,
        final double halfX,
        final double halfY,
        final double halfZ
    ) {
        final AABB inflated = shapePart.inflate(halfX, halfY, halfZ);
        if (inflated.contains(to) || inflated.contains(from)) {
            return true;
        }
        final double[] scale = {1.0};
        final Direction direction = AABB.getDirection(
            inflated,
            from,
            scale,
            null,
            to.x - from.x,
            to.y - from.y,
            to.z - from.z
        );
        return direction != null;
    }
}
