package lightcone.entity;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.entity.Entity;

/**
 * 依距離排序，結果和 {@code list.sort(Comparator.comparingDouble(body::distanceToSqr))} 完全相同，
 * 包括距離相同時維持原本的先後。每個實體只算一次距離，也不需要在排序途中讀取實體。
 */
public final class DistanceSort {

    private DistanceSort() {}

    public static <T extends Entity> void sort(final List<T> entities, final Entity body) {
        final int size = entities.size();
        if (size < 2) {
            return;
        }
        final double[] distances = new double[size];
        for (int i = 0; i < size; ++i) {
            distances[i] = body.distanceToSqr(entities.get(i));
        }
        final int[] order = order(distances);
        final Object[] before = entities.toArray();
        for (int i = 0; i < size; ++i) {
            @SuppressWarnings("unchecked") final T entity = (T) before[order[i]];
            entities.set(i, entity);
        }
    }

    /** 由小到大的索引，相同時索引小的在前。距離不可以是負數；NaN 排在最後，和 {@link Double#compare} 相同。 */
    static int[] order(final double[] distances) {
        final int size = distances.length;
        final int indexBits = size < 2 ? 1 : Integer.SIZE - Integer.numberOfLeadingZeros(size - 1);
        final long indexMask = (1L << indexBits) - 1L;
        final long[] keys = new long[size];
        for (int i = 0; i < size; ++i) {
            // 非負的 double 依位元比較的順序和數值相同；尾數最低的幾位讓給索引，誤差在下面修正。
            keys[i] = Double.doubleToLongBits(distances[i]) & ~indexMask | i;
        }
        Arrays.sort(keys);
        final int[] order = new int[size];
        for (int i = 0; i < size; ++i) {
            final int index = (int) (keys[i] & indexMask);
            final double distance = distances[index];
            int at = i;
            while (at > 0) {
                final int previous = order[at - 1];
                final int compared = Double.compare(distances[previous], distance);
                if (compared < 0 || compared == 0 && previous < index) {
                    break;
                }
                order[at] = previous;
                --at;
            }
            order[at] = index;
        }
        return order;
    }
}
