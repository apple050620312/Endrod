package lightcone.region;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToLongFunction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;

/**
 * 區域合併後，實體與方塊實體的執行順序仍和一直在同一區時相同。
 *
 * <p>排進執行清單時取得一個遞增的序號。清單只會往後加，所以永遠依序號排列；分割時照原本的順序分配，
 * 合併時把兩份已經排好的清單交錯接起來，不必重新排序。平常的 tick 不會讀取序號。
 */
public final class TickOrder {

    private static final AtomicLong NEXT = new AtomicLong();

    private TickOrder() {}

    /** 排進執行清單的最後面時呼叫。 */
    public static void stamp(final Entity entity) {
        entity.lightcone$tickOrder = NEXT.incrementAndGet();
    }

    /** 排進執行清單的最後面時呼叫。 */
    public static void stamp(final TickingBlockEntity ticker) {
        ticker.lightcone$setTickOrder(NEXT.incrementAndGet());
    }

    /** 回傳合併後的清單，可能是 {@code into} 本身。兩份都不可以正在走訪。 */
    public static <E> IteratorSafeOrderedReferenceSet<E> merge(final IteratorSafeOrderedReferenceSet<E> into, final IteratorSafeOrderedReferenceSet<E> from,
                                                               final ToLongFunction<? super E> order) {
        if (from.size() == 0) {
            return into;
        }
        if (into.size() == 0) {
            return from;
        }
        final int size = into.size() + from.size();
        final IteratorSafeOrderedReferenceSet<E> ret = new IteratorSafeOrderedReferenceSet<>(size, 0.75f, Math.max(16, size), 0.2);
        final Iterator<E> a = into.unsafeIterator();
        final Iterator<E> b = from.unsafeIterator();
        E nextA = a.next();
        E nextB = b.next();
        while (nextA != null || nextB != null) {
            if (nextB == null || nextA != null && order.applyAsLong(nextA) <= order.applyAsLong(nextB)) {
                ret.add(nextA);
                nextA = a.hasNext() ? a.next() : null;
            } else {
                ret.add(nextB);
                nextB = b.hasNext() ? b.next() : null;
            }
        }
        return ret;
    }

    /** 把 {@code from} 併入 {@code into}。從後面往前放，{@code into} 開頭不受影響的部分不會搬動。 */
    public static <E> void merge(final List<E> into, final List<E> from, final ToLongFunction<? super E> order) {
        int a = into.size() - 1;
        int b = from.size() - 1;
        into.addAll(from);
        for (int to = into.size() - 1; b >= 0; --to) {
            if (a >= 0 && order.applyAsLong(into.get(a)) > order.applyAsLong(from.get(b))) {
                into.set(to, into.get(a--));
            } else {
                into.set(to, from.get(b--));
            }
        }
    }

    /** 回傳合併後的佇列，兩份原本的佇列會被清空。 */
    public static <E> ArrayDeque<E> merge(final ArrayDeque<E> into, final ArrayDeque<E> from, final ToLongFunction<? super E> order) {
        final ArrayDeque<E> ret = new ArrayDeque<>(into.size() + from.size());
        while (!into.isEmpty() || !from.isEmpty()) {
            final boolean first = from.isEmpty() || !into.isEmpty() && order.applyAsLong(into.peekFirst()) <= order.applyAsLong(from.peekFirst());
            ret.addLast((first ? into : from).pollFirst());
        }
        return ret;
    }
}
