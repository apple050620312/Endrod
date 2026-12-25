package lightcone.entity;

import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 碰撞判斷必須和原本逐盒檢查的結果相同。 */
class ShapeCollisionsTest {

    @Test
    void matchesTheOriginalCheck() {
        final AABB[] movers = {
            new AABB(0.0, 0.0, 0.0, 0.6, 1.8, 0.6),
            new AABB(-1.2, 4.0, 8.5, -0.4, 4.9, 9.3),
            new AABB(10.0, 64.0, -3.0, 10.0, 64.0, -3.0)
        };
        final AABB[] shapes = {
            new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
            new AABB(0.2, 0.0, 0.2, 0.8, 0.5, 0.8),
            new AABB(5.0, 5.0, 5.0, 6.0, 6.0, 6.0),
            new AABB(-2.0, 3.5, 8.0, 0.0, 5.0, 10.0)
        };
        final Vec3[] vectors = {
            new Vec3(0.0, 0.0, 0.0),
            new Vec3(0.3, 0.0, 0.0),
            new Vec3(0.0, -0.4, 0.0),
            new Vec3(-1.5, 0.2, 0.7),
            new Vec3(2.0, 2.0, 2.0),
            new Vec3(1.0E-8, 0.0, 0.0)
        };

        for (final AABB mover : movers) {
            for (final AABB shape : shapes) {
                for (final Vec3 vector : vectors) {
                    final boolean expected = mover.collidedAlongVector(vector, List.of(shape));
                    assertEquals(expected, ShapeCollisions.collidedAlongVector(mover, vector, shape), mover + " " + shape + " " + vector);
                    assertEquals(expected, ShapeCollisions.collidedAlongVector(mover, vector, List.of(shape)), mover + " " + shape + " " + vector);
                    assertEquals(
                        expected,
                        ShapeCollisions.collidedAlongVector(mover, vector, shape.maxX, shape.maxY, shape.maxZ, shape.minX, shape.minY, shape.minZ),
                        mover + " " + shape + " " + vector
                    );
                }
            }
        }
    }

    @Test
    void stopsAtTheFirstHitInTheSameOrder() {
        final AABB mover = new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0);
        final List<AABB> shapes = List.of(
            new AABB(8.0, 8.0, 8.0, 9.0, 9.0, 9.0),
            new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
            new AABB(0.1, 0.1, 0.1, 0.2, 0.2, 0.2)
        );
        final Vec3 vector = new Vec3(0.0, 0.0, 0.0);
        assertEquals(mover.collidedAlongVector(vector, shapes), ShapeCollisions.collidedAlongVector(mover, vector, shapes));
    }
}
