package lightcone.region;

import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;

/** 依 section 與期限存放的排程，在區域合併時搬移。 */
public final class SectionTasks {

    private SectionTasks() {}

    /**
     * 把 {@code from} 併入 {@code into}，期限加上 {@code tickOffset}。
     *
     * <p>同一個 section 平常只會在一個區域內。分割時找不到歸屬的排程會被放到別的區域，之後合併就可能兩邊都有，
     * 所以要逐期限合併，不可以直接覆蓋。
     *
     * @param fromExtraHolds {@code from} 先前合併時多出來的參照數，會加到 {@code extraHolds}
     * @param extraHolds 每個有排程的 section 都持有一個工作參照。兩邊都有時會多出一個，記在這裡，排程清空時一起放掉
     */
    public static <T> void merge(final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<T>>> from,
                                 final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<T>>> into,
                                 final long tickOffset, final Long2IntOpenHashMap fromExtraHolds, final Long2IntOpenHashMap extraHolds) {
        for (final Long2IntMap.Entry entry : fromExtraHolds.long2IntEntrySet()) {
            extraHolds.addTo(entry.getLongKey(), entry.getIntValue());
        }
        for (final Long2ObjectMap.Entry<Long2ObjectOpenHashMap<List<T>>> entry : from.long2ObjectEntrySet()) {
            final long sectionKey = entry.getLongKey();
            final Long2ObjectOpenHashMap<List<T>> source = entry.getValue();
            final Long2ObjectOpenHashMap<List<T>> existing = into.get(sectionKey);
            final Long2ObjectOpenHashMap<List<T>> target = existing != null ? existing : new Long2ObjectOpenHashMap<>(source.size());

            for (final Long2ObjectMap.Entry<List<T>> tasks : source.long2ObjectEntrySet()) {
                final List<T> sameDeadline = target.putIfAbsent(tasks.getLongKey() + tickOffset, tasks.getValue());
                if (sameDeadline != null) {
                    sameDeadline.addAll(tasks.getValue());
                }
            }

            if (existing != null) {
                extraHolds.addTo(sectionKey, 1);
            } else {
                into.put(sectionKey, target);
            }
        }
    }
}
