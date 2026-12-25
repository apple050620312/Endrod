package lightcone.world;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 走訪實體碰到的方塊。順序和 {@code BlockPos.betweenClosed}、{@code BlockPos.betweenCornersInDirection} 相同。
 *
 * <p>每次交給處理函式的座標只在這一次呼叫期間有效，和原本的可變座標相同。處理函式回傳 false 就停下。
 */
public final class BlockSteps {

    private BlockSteps() {}

    /** 盒子蓋到的方塊，先動 x，再動 y，最後動 z。 */
    public static boolean visitClosed(final AABB box, final Predicate<BlockPos> visitor) {
        final int floorMinX = Mth.floor(box.minX);
        final int floorMinY = Mth.floor(box.minY);
        final int floorMinZ = Mth.floor(box.minZ);
        final int floorMaxX = Mth.floor(box.maxX);
        final int floorMaxY = Mth.floor(box.maxY);
        final int floorMaxZ = Mth.floor(box.maxZ);
        final int minX = Math.min(floorMinX, floorMaxX);
        final int minY = Math.min(floorMinY, floorMaxY);
        final int minZ = Math.min(floorMinZ, floorMaxZ);
        final int maxX = Math.max(floorMinX, floorMaxX);
        final int maxY = Math.max(floorMinY, floorMaxY);
        final int maxZ = Math.max(floorMinZ, floorMaxZ);
        final int width = maxX - minX + 1;
        final int height = maxY - minY + 1;
        final int depth = maxZ - minZ + 1;
        final int end = width * height * depth;
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int index = 0; index < end; index++) {
            final int x = index % width;
            final int slice = index / width;
            final int y = slice % height;
            final int z = slice / height;
            cursor.set(minX + x, minY + y, minZ + z);
            if (!visitor.test(cursor)) {
                return false;
            }
        }
        return true;
    }

    /** 由移動方向決定起點，再依軸的先後順序走訪。 */
    public static boolean visitCorners(final AABB box, final Vec3 direction, final Predicate<BlockPos> visitor) {
        return visitCorners(
            Mth.floor(box.minX),
            Mth.floor(box.minY),
            Mth.floor(box.minZ),
            Mth.floor(box.maxX),
            Mth.floor(box.maxY),
            Mth.floor(box.maxZ),
            direction,
            visitor
        );
    }

    /** 由移動方向決定起點，再依軸的先後順序走訪。 */
    public static boolean visitCorners(
        final int firstX,
        final int firstY,
        final int firstZ,
        final int secondX,
        final int secondY,
        final int secondZ,
        final Vec3 direction,
        final Predicate<BlockPos> visitor
    ) {
        final int minX = Math.min(firstX, secondX);
        final int minY = Math.min(firstY, secondY);
        final int minZ = Math.min(firstZ, secondZ);
        final int maxX = Math.max(firstX, secondX);
        final int maxY = Math.max(firstY, secondY);
        final int maxZ = Math.max(firstZ, secondZ);
        final int startX = direction.x >= 0.0 ? minX : maxX;
        final int startY = direction.y >= 0.0 ? minY : maxY;
        final int startZ = direction.z >= 0.0 ? minZ : maxZ;
        final var axes = Direction.axisStepOrder(direction);
        final Direction.Axis firstAxis = axes.get(0);
        final Direction.Axis secondAxis = axes.get(1);
        final Direction.Axis thirdAxis = axes.get(2);
        final Direction firstDir = direction.get(firstAxis) >= 0.0 ? firstAxis.getPositive() : firstAxis.getNegative();
        final Direction secondDir = direction.get(secondAxis) >= 0.0 ? secondAxis.getPositive() : secondAxis.getNegative();
        final Direction thirdDir = direction.get(thirdAxis) >= 0.0 ? thirdAxis.getPositive() : thirdAxis.getNegative();
        final int firstMax = firstAxis.choose(maxX - minX, maxY - minY, maxZ - minZ);
        final int secondMax = secondAxis.choose(maxX - minX, maxY - minY, maxZ - minZ);
        final int thirdMax = thirdAxis.choose(maxX - minX, maxY - minY, maxZ - minZ);
        final int firstStepX = firstDir.getStepX();
        final int firstStepY = firstDir.getStepY();
        final int firstStepZ = firstDir.getStepZ();
        final int secondStepX = secondDir.getStepX();
        final int secondStepY = secondDir.getStepY();
        final int secondStepZ = secondDir.getStepZ();
        final int thirdStepX = thirdDir.getStepX();
        final int thirdStepY = thirdDir.getStepY();
        final int thirdStepZ = thirdDir.getStepZ();
        final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int first = 0;
        int second = 0;
        int third = 0;
        while (true) {
            cursor.set(
                startX + firstStepX * first + secondStepX * second + thirdStepX * third,
                startY + firstStepY * first + secondStepY * second + thirdStepY * third,
                startZ + firstStepZ * first + secondStepZ * second + thirdStepZ * third
            );
            if (!visitor.test(cursor)) {
                return false;
            }
            if (third < thirdMax) {
                third++;
            } else if (second < secondMax) {
                second++;
                third = 0;
            } else if (first < firstMax) {
                first++;
                third = 0;
                second = 0;
            } else {
                return true;
            }
        }
    }
}
