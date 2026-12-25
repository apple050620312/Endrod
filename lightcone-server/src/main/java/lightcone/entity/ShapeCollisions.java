package lightcone.entity;

import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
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
        final Vec3 from = center(box);
        final double toX = from.x + vector.x;
        final double toY = from.y + vector.y;
        final double toZ = from.z + vector.z;
        final double halfX = box.getXsize() * 0.5 - 1.0E-7;
        final double halfY = box.getYsize() * 0.5 - 1.0E-7;
        final double halfZ = box.getZsize() * 0.5 - 1.0E-7;
        for (int i = 0, size = aabbs.size(); i < size; i++) {
            if (hits(from, toX, toY, toZ, aabbs.get(i).minX, aabbs.get(i).minY, aabbs.get(i).minZ, aabbs.get(i).maxX, aabbs.get(i).maxY, aabbs.get(i).maxZ, halfX, halfY, halfZ)) {
                return true;
            }
        }
        return false;
    }

    /** 這段移動有沒有碰到這一個盒子。 */
    public static boolean collidedAlongVector(final AABB box, final Vec3 vector, final AABB shapePart) {
        return collidedAlongVector(box, vector, shapePart.minX, shapePart.minY, shapePart.minZ, shapePart.maxX, shapePart.maxY, shapePart.maxZ);
    }

    /** 這段移動有沒有碰到這一組邊界。邊界會先依盒子建構的方式排好大小。 */
    public static boolean collidedAlongVector(
        final AABB box,
        final Vec3 vector,
        final double minX,
        final double minY,
        final double minZ,
        final double maxX,
        final double maxY,
        final double maxZ
    ) {
        final Vec3 from = center(box);
        return hits(
            from,
            from.x + vector.x,
            from.y + vector.y,
            from.z + vector.z,
            minX,
            minY,
            minZ,
            maxX,
            maxY,
            maxZ,
            box.getXsize() * 0.5 - 1.0E-7,
            box.getYsize() * 0.5 - 1.0E-7,
            box.getZsize() * 0.5 - 1.0E-7
        );
    }

    private static Vec3 center(final AABB box) {
        return new Vec3(
            Mth.lerp(0.5, box.minX, box.maxX),
            Mth.lerp(0.5, box.minY, box.maxY),
            Mth.lerp(0.5, box.minZ, box.maxZ)
        );
    }

    private static boolean hits(
        final Vec3 from,
        final double toX,
        final double toY,
        final double toZ,
        final double shapeMinX,
        final double shapeMinY,
        final double shapeMinZ,
        final double shapeMaxX,
        final double shapeMaxY,
        final double shapeMaxZ,
        final double halfX,
        final double halfY,
        final double halfZ
    ) {
        final double orderedMinX = Math.min(shapeMinX, shapeMaxX);
        final double orderedMinY = Math.min(shapeMinY, shapeMaxY);
        final double orderedMinZ = Math.min(shapeMinZ, shapeMaxZ);
        final double orderedMaxX = Math.max(shapeMinX, shapeMaxX);
        final double orderedMaxY = Math.max(shapeMinY, shapeMaxY);
        final double orderedMaxZ = Math.max(shapeMinZ, shapeMaxZ);
        final double inflatedMinX = Math.min(orderedMinX - halfX, orderedMaxX + halfX);
        final double inflatedMinY = Math.min(orderedMinY - halfY, orderedMaxY + halfY);
        final double inflatedMinZ = Math.min(orderedMinZ - halfZ, orderedMaxZ + halfZ);
        final double inflatedMaxX = Math.max(orderedMinX - halfX, orderedMaxX + halfX);
        final double inflatedMaxY = Math.max(orderedMinY - halfY, orderedMaxY + halfY);
        final double inflatedMaxZ = Math.max(orderedMinZ - halfZ, orderedMaxZ + halfZ);
        if (contains(inflatedMinX, inflatedMinY, inflatedMinZ, inflatedMaxX, inflatedMaxY, inflatedMaxZ, toX, toY, toZ)
            || contains(inflatedMinX, inflatedMinY, inflatedMinZ, inflatedMaxX, inflatedMaxY, inflatedMaxZ, from.x, from.y, from.z)) {
            return true;
        }
        final double[] scale = {1.0};
        final Direction direction = AABB.getDirection(
            inflatedMinX,
            inflatedMinY,
            inflatedMinZ,
            inflatedMaxX,
            inflatedMaxY,
            inflatedMaxZ,
            from,
            scale,
            null,
            toX - from.x,
            toY - from.y,
            toZ - from.z
        );
        return direction != null;
    }

    private static boolean contains(
        final double minX,
        final double minY,
        final double minZ,
        final double maxX,
        final double maxY,
        final double maxZ,
        final double x,
        final double y,
        final double z
    ) {
        return x >= minX && x < maxX && y >= minY && y < maxY && z >= minZ && z < maxZ;
    }
}
