package lightcone.memory;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 記錄應該要被回收、卻還活著的物件。只用弱參照，不會延長物件的壽命。
 *
 * <p>物件還活著不代表有人留著它，也可能只是還沒輪到回收，所以同時記錄離開之後有沒有完整回收過。
 */
public final class RetentionWatch<T> {

    /** @param collected 離開之後已經完整回收過，仍然活著：一定還有人留著它 */
    public record Retained(String name, long ageMillis, boolean collected) {}

    private static final class Entry<T> extends WeakReference<T> {
        private final String name;
        private final long since = System.nanoTime();
        private final long full = fullCollections();
        private final long concurrent = concurrentCollections();

        private Entry(final T value, final String name, final ReferenceQueue<T> queue) {
            super(value, queue);
            this.name = name;
        }
    }

    // 並行回收開始之後才離開的物件，那一輪不會回收；G1 每一輪又會計數兩次，所以要多等幾次才能確定。
    private static final int CONCURRENT_COLLECTIONS_NEEDED = 3;
    private static final List<GarbageCollectorMXBean> FULL = collectors("G1 Old Generation", "PS MarkSweep", "MarkSweepCompact");
    private static final List<GarbageCollectorMXBean> CONCURRENT = collectors("G1 Concurrent GC", "ZGC Major Cycles", "ZGC Cycles", "Shenandoah Cycles");

    private final Set<Entry<T>> entries = ConcurrentHashMap.newKeySet();
    private final ReferenceQueue<T> queue = new ReferenceQueue<>();

    /** 物件已經不該再被使用時呼叫。可以從任何執行緒呼叫。 */
    public void track(final T value, final String name) {
        this.removeCollected();
        this.entries.add(new Entry<>(value, name, this.queue));
    }

    /** 還活著的物件，最久的在前面。 */
    public List<Retained> retained() {
        this.removeCollected();
        final long now = System.nanoTime();
        final long full = fullCollections();
        final long concurrent = concurrentCollections();
        final List<Entry<T>> oldestFirst = new ArrayList<>(this.entries);
        oldestFirst.sort((a, b) -> Long.compare(a.since - b.since, 0L)); // nanoTime 只能比較差距
        final List<Retained> ret = new ArrayList<>();
        for (final Entry<T> entry : oldestFirst) {
            if (!entry.refersTo(null)) {
                ret.add(new Retained(entry.name, (now - entry.since) / 1_000_000L,
                    full > entry.full || concurrent - entry.concurrent >= CONCURRENT_COLLECTIONS_NEEDED));
            }
        }
        return ret;
    }

    private void removeCollected() {
        for (Object entry; (entry = this.queue.poll()) != null;) {
            this.entries.remove(entry);
        }
    }

    private static List<GarbageCollectorMXBean> collectors(final String... names) {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().filter(bean -> List.of(names).contains(bean.getName())).toList();
    }

    private static long fullCollections() {
        return FULL.stream().mapToLong(GarbageCollectorMXBean::getCollectionCount).sum();
    }

    private static long concurrentCollections() {
        return CONCURRENT.stream().mapToLong(GarbageCollectorMXBean::getCollectionCount).sum();
    }
}
