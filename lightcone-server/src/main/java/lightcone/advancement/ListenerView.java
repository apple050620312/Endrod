package lightcone.advancement;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/** 一位玩家仍在等待的條件：共用的條件清單，加上每個條件一個位元。走訪順序和 {@link HashMap} 相同。 */
final class ListenerView<K, V> extends AbstractMap<K, V> {

    private final Entry<K, V>[] order;
    private final int capacity;
    private final long[] active;
    private int size;

    /** @param order 依照桶數 {@code capacity} 的走訪順序排好的條件；共用，不可以修改 */
    ListenerView(final Entry<K, V>[] order, final int capacity) {
        this.order = order;
        this.capacity = capacity;
        this.active = new long[(order.length + 63) >> 6];
        Arrays.fill(this.active, -1L);
        if ((order.length & 63) != 0) {
            this.active[this.active.length - 1] = (1L << order.length) - 1L;
        }
        this.size = order.length;
    }

    private ListenerView(final ListenerView<K, V> from) {
        this.order = from.order;
        this.capacity = from.capacity;
        this.active = from.active.clone();
        this.size = from.size;
    }

    ListenerView<K, V> copy() {
        return new ListenerView<>(this);
    }

    /** 換成內容、桶數與走訪順序都相同的 {@link HashMap}，之後可以任意修改。 */
    HashMap<K, V> toHashMap() {
        final HashMap<K, V> ret = new HashMap<>(this.capacity);
        for (final Entry<K, V> entry : this.entrySet()) {
            ret.put(entry.getKey(), entry.getValue());
        }
        return ret;
    }

    boolean deactivate(final Object key) {
        final int index = this.find(key);
        if (index < 0) {
            return false;
        }
        this.active[index >> 6] &= ~(1L << index);
        --this.size;
        return true;
    }

    /** 仍在等待的條件的位置；沒有時回傳 -1。 */
    private int find(final Object key) {
        final int mask = this.capacity - 1;
        final int bucket = TriggerGroup.spread(key) & mask;
        int low = 0;
        int high = this.order.length;
        while (low < high) {
            final int middle = (low + high) >>> 1;
            if ((TriggerGroup.spread(this.order[middle].getKey()) & mask) < bucket) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        for (; low < this.order.length; ++low) {
            final K candidate = this.order[low].getKey();
            if ((TriggerGroup.spread(candidate) & mask) != bucket) {
                return -1;
            }
            if (candidate.equals(key)) {
                return (this.active[low >> 6] & (1L << low)) == 0L ? -1 : low;
            }
        }
        return -1;
    }

    @Override
    public int size() {
        return this.size;
    }

    @Override
    public boolean containsKey(final Object key) {
        return key != null && this.find(key) >= 0;
    }

    @Override
    public V get(final Object key) {
        final int index = key == null ? -1 : this.find(key);
        return index < 0 ? null : this.order[index].getValue();
    }

    @Override
    public Set<Entry<K, V>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<K, V>> iterator() {
                return new ActiveIterator();
            }

            @Override
            public int size() {
                return ListenerView.this.size;
            }
        };
    }

    private final class ActiveIterator implements Iterator<Entry<K, V>> {

        private int word;
        private long remaining = ListenerView.this.active.length == 0 ? 0L : ListenerView.this.active[0];

        @Override
        public boolean hasNext() {
            while (this.remaining == 0L) {
                if (this.word + 1 >= ListenerView.this.active.length) {
                    return false;
                }
                this.remaining = ListenerView.this.active[++this.word];
            }
            return true;
        }

        @Override
        public Entry<K, V> next() {
            if (!this.hasNext()) {
                throw new NoSuchElementException();
            }
            final int bit = Long.numberOfTrailingZeros(this.remaining);
            this.remaining &= this.remaining - 1L;
            return ListenerView.this.order[(this.word << 6) + bit];
        }
    }
}
