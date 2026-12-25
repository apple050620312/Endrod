package lightcone.world;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 方塊走訪必須和原本的迭代器選到同一串座標，停下的位置也相同。 */
class BlockStepsTest {

    @Test
    void closedBoxMatchesTheIterator() {
        final AABB[] boxes = {
            new AABB(0.0, 0.0, 0.0, 0.6, 1.8, 0.6),
            new AABB(-1.2, 63.1, -0.2, -0.4, 64.9, 0.8),
            new AABB(4.0, 70.0, 4.0, 5.0, 71.0, 5.0),
            new AABB(-0.1, -0.1, -0.1, 0.1, 0.1, 0.1),
            new AABB(2.4, 3.4, 4.4, 1.1, 2.1, 3.1)
        };
        for (final AABB box : boxes) {
            assertEquals(closed(box), visited(box), box.toString());
        }
    }

    @Test
    void cornersMatchTheIterator() {
        final AABB box = new AABB(10.2, 64.0, -3.4, 11.1, 65.8, -2.2);
        final Vec3[] directions = {
            new Vec3(0.4, -0.1, 0.8),
            new Vec3(-0.8, 0.2, 0.1),
            new Vec3(0.5, 0.0, -0.5),
            new Vec3(0.0, 0.0, 0.0),
            new Vec3(-1.0, -1.0, -1.0)
        };
        for (final Vec3 direction : directions) {
            assertEquals(corners(box, direction), visitedCorners(box, direction), direction.toString());
            assertEquals(
                corners(1, 2, 3, 4, 2, 5, direction),
                visitedCorners(1, 2, 3, 4, 2, 5, direction),
                direction.toString()
            );
        }
    }

    @Test
    void stopsAtTheFirstRejectedBlock() {
        final AABB box = new AABB(0.0, 0.0, 0.0, 1.2, 0.2, 0.2);
        final List<BlockPos> seen = new ArrayList<>();
        final boolean finished = BlockSteps.visitClosed(box, pos -> {
            seen.add(pos.immutable());
            return seen.size() < 2;
        });
        assertFalse(finished);
        assertEquals(closed(box).subList(0, 2), seen);
    }

    private static List<BlockPos> visited(final AABB box) {
        final List<BlockPos> positions = new ArrayList<>();
        BlockSteps.visitClosed(box, pos -> {
            positions.add(pos.immutable());
            return true;
        });
        return positions;
    }

    private static List<BlockPos> closed(final AABB box) {
        final List<BlockPos> positions = new ArrayList<>();
        for (final BlockPos pos : BlockPos.betweenClosed(box)) {
            positions.add(pos.immutable());
        }
        return positions;
    }

    private static List<BlockPos> visitedCorners(final AABB box, final Vec3 direction) {
        final List<BlockPos> positions = new ArrayList<>();
        BlockSteps.visitCorners(box, direction, pos -> {
            positions.add(pos.immutable());
            return true;
        });
        return positions;
    }

    private static List<BlockPos> corners(final AABB box, final Vec3 direction) {
        final List<BlockPos> positions = new ArrayList<>();
        for (final BlockPos pos : BlockPos.betweenCornersInDirection(box, direction)) {
            positions.add(pos.immutable());
        }
        return positions;
    }

    private static List<BlockPos> visitedCorners(
        final int firstX, final int firstY, final int firstZ, final int secondX, final int secondY, final int secondZ, final Vec3 direction
    ) {
        final List<BlockPos> positions = new ArrayList<>();
        BlockSteps.visitCorners(firstX, firstY, firstZ, secondX, secondY, secondZ, direction, pos -> {
            positions.add(pos.immutable());
            return true;
        });
        return positions;
    }

    private static List<BlockPos> corners(
        final int firstX, final int firstY, final int firstZ, final int secondX, final int secondY, final int secondZ, final Vec3 direction
    ) {
        final List<BlockPos> positions = new ArrayList<>();
        for (final BlockPos pos : BlockPos.betweenCornersInDirection(firstX, firstY, firstZ, secondX, secondY, secondZ, direction)) {
            positions.add(pos.immutable());
        }
        return positions;
    }
}
