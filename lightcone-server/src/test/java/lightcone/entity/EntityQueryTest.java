package lightcone.entity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Comparator;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

class EntityQueryTest {

    /** 排序和穩定的比較器排序完全相同，包括只差最低幾位、完全相同與特殊值的距離。 */
    @Test
    void distanceOrderMatchesStableSort() {
        final Random random = new Random(7);
        final double[] special = {0.0, Double.MIN_VALUE, Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.NaN};
        for (int round = 0; round < 20_000; ++round) {
            final double[] distances = new double[random.nextInt(round % 100 == 0 ? 3000 : 40)];
            final double base = random.nextDouble() * 1000.0;
            for (int i = 0; i < distances.length; ++i) {
                distances[i] = switch (random.nextInt(8)) {
                    case 0 -> base;
                    case 1, 2 -> Double.longBitsToDouble(Double.doubleToLongBits(base) + random.nextInt(5000));
                    case 3 -> special[random.nextInt(special.length)];
                    default -> random.nextDouble() * 1000.0;
                };
            }
            final int[] expected = IntStream.range(0, distances.length).boxed()
                .sorted(Comparator.comparingDouble(i -> distances[i])).mapToInt(Integer::intValue).toArray();
            assertArrayEquals(expected, DistanceSort.order(distances));
        }
    }

    /** 只剛好碰到邊緣不算相交，和 {@link AABB#intersects(AABB)} 相同。 */
    @Test
    void boxesNeverRejectIntersecting() {
        final Random random = new Random(11);
        final SectionBoxes boxes = new SectionBoxes();
        for (int i = 0; i < 2_000_000; ++i) {
            final AABB a = box(random);
            final AABB b = box(random);
            boxes.set(i & 3, a);
            final boolean horizontal = a.minX < b.maxX && a.maxX > b.minX && a.minZ < b.maxZ && a.maxZ > b.minZ;
            assertEquals(horizontal, boxes.mayIntersect(i & 3, b));
        }
    }

    private static AABB box(final Random random) {
        final double scale = random.nextInt(4) == 0 ? 0.3 : 0.5; // 0.5 的倍數可以精確表示，常常剛好貼齊
        final double x = (random.nextInt(9) - 4) * scale;
        final double z = (random.nextInt(9) - 4) * scale;
        return new AABB(x, 0.0, z, x + random.nextInt(4) * scale, 1.0, z + random.nextInt(4) * scale);
    }
}
