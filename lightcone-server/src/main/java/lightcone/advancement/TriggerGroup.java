package lightcone.advancement;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 同一種觸發器的所有條件，所有玩家共用，建立後不再改變。
 *
 * <p>同時符合多個條件時，授予的先後取決於 {@link HashMap} 的走訪順序。這裡算出「依序放進 {@link HashMap}」
 * 之後的走訪順序，讓共用前後的授予順序相同。
 */
final class TriggerGroup<K, V> {

    private static final int INITIAL_CAPACITY = 16;
    private static final int TREEIFY_THRESHOLD = 8;
    private static final int MIN_TREEIFY_CAPACITY = 64;

    /** 走訪順序無法重現，要改用真正的 {@link HashMap}。 */
    static final int IRREGULAR = -1;

    /** 依照原本放進 {@link HashMap} 的順序。 */
    private final Map.Entry<K, V>[] entries;
    private final Map<Integer, Map.Entry<K, V>[]> orderByCapacity = new HashMap<>();
    private final Map<K, V> all;

    @SuppressWarnings("unchecked")
    TriggerGroup(final List<Map.Entry<K, V>> entries) {
        this.entries = entries.toArray(new Map.Entry[0]);
        this.all = this.without(new boolean[this.entries.length]);
    }

    static int spread(final Object key) {
        final int hash = key.hashCode();
        return hash ^ (hash >>> 16);
    }

    int size() {
        return this.entries.length;
    }

    /** 沒有任何例外的玩家共用的同一份；不可以修改。 */
    Map<K, V> all() {
        return this.all;
    }

    Map<K, V> copyOfAll() {
        return this.all instanceof ListenerView<K, V> view ? view.copy() : this.without(new boolean[this.entries.length]);
    }

    /**
     * 去掉一部分條件。
     *
     * @param excluded 依照放入順序，標記不要放入的條件
     */
    Map<K, V> without(final boolean[] excluded) {
        final int capacity = this.capacityOf(excluded);
        if (capacity == IRREGULAR) {
            final Map<K, V> ret = new HashMap<>();
            for (int i = 0; i < this.entries.length; ++i) {
                if (!excluded[i]) {
                    ret.put(this.entries[i].getKey(), this.entries[i].getValue());
                }
            }
            return ret;
        }
        final ListenerView<K, V> ret = new ListenerView<>(this.order(capacity), capacity);
        for (int i = 0; i < this.entries.length; ++i) {
            if (excluded[i]) {
                ret.deactivate(this.entries[i].getKey());
            }
        }
        return ret;
    }

    /** 依序放入沒有排除的條件之後，{@link HashMap} 的桶數。 */
    private int capacityOf(final boolean[] excluded) {
        int capacity = INITIAL_CAPACITY;
        int[] chains = new int[capacity];
        int size = 0;
        for (int i = 0; i < this.entries.length; ++i) {
            if (excluded[i]) {
                continue;
            }
            boolean grow = false;
            if (++chains[spread(this.entries[i].getKey()) & (capacity - 1)] > TREEIFY_THRESHOLD) {
                if (capacity >= MIN_TREEIFY_CAPACITY) {
                    return IRREGULAR; // 桶會改成樹，順序不再是放入的順序
                }
                grow = true;
            }
            ++size;
            // 桶太長和總數太多各自會擴大一次
            for (int step = (grow ? 1 : 0) + (size > (grow ? capacity * 2 : capacity) / 4 * 3 ? 1 : 0); step > 0; --step) {
                capacity *= 2;
                chains = new int[capacity];
                for (int k = 0; k <= i; ++k) {
                    if (!excluded[k]) {
                        ++chains[spread(this.entries[k].getKey()) & (capacity - 1)];
                    }
                }
            }
        }
        for (final int chain : chains) {
            if (chain > TREEIFY_THRESHOLD) {
                return IRREGULAR; // 複製時會提早改成樹
            }
        }
        return capacity;
    }

    private Map.Entry<K, V>[] order(final int capacity) {
        synchronized (this.orderByCapacity) {
            Map.Entry<K, V>[] ret = this.orderByCapacity.get(capacity);
            if (ret == null) {
                ret = this.entries.clone();
                // 穩定排序：同一個桶內維持放入的順序
                Arrays.sort(ret, (a, b) -> Integer.compare(spread(a.getKey()) & (capacity - 1), spread(b.getKey()) & (capacity - 1)));
                this.orderByCapacity.put(capacity, ret);
            }
            return ret;
        }
    }
}
