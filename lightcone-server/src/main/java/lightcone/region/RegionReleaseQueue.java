package lightcone.region;

import ca.spottedleaf.concurrentutil.map.concurrent.longs.ConcurrentChainedLong2ReferenceHashTable;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import lightcone.config.LightConeConfig;

/**
 * 已降級、等著移出切區的區塊，依 section 分組。
 *
 * <p>除了 {@link #isEmpty()} 與 {@link #dueSections}，呼叫時都必須持有該 section 的票券鎖。
 * 期限使用 {@link System#nanoTime()}，合併與分割時不需要換算。
 */
public final class RegionReleaseQueue {

    private static final long NANOS_PER_TICK = 50_000_000L;
    private static final long RETRY_NANOS = 20L * NANOS_PER_TICK;

    public final int coordinateShift;
    private final long delayNanos;
    private final ConcurrentChainedLong2ReferenceHashTable<Section> sections = new ConcurrentChainedLong2ReferenceHashTable<>();

    public RegionReleaseQueue(final int coordinateShift) {
        this(coordinateShift, LightConeConfig.get().regions.releaseDelayTicks());
    }

    RegionReleaseQueue(final int coordinateShift, final int delayTicks) {
        this.coordinateShift = coordinateShift;
        this.delayNanos = delayTicks * NANOS_PER_TICK;
    }

    private static final class Section {
        // 區塊座標 -> 期限
        private final Long2LongLinkedOpenHashMap deadlines = new Long2LongLinkedOpenHashMap();
        // 最早的期限。可能偏早，不會偏晚
        private volatile long earliest;
    }

    private long sectionKey(final int chunkX, final int chunkZ) {
        return CoordinateUtils.getChunkKey(chunkX >> this.coordinateShift, chunkZ >> this.coordinateShift);
    }

    public boolean isEmpty() {
        return this.sections.isEmpty();
    }

    /** 已經在佇列內時不會延後期限。 */
    public void add(final int chunkX, final int chunkZ) {
        final long key = this.sectionKey(chunkX, chunkZ);
        final long deadline = System.nanoTime() + this.delayNanos;
        Section section = this.sections.get(key);
        if (section == null) {
            section = new Section();
            section.earliest = deadline;
            this.sections.put(key, section);
        } else if (deadline - section.earliest < 0L) {
            section.earliest = deadline;
        }
        section.deadlines.putIfAbsent(CoordinateUtils.getChunkKey(chunkX, chunkZ), deadline);
    }

    public void retryLater(final int chunkX, final int chunkZ) {
        final Section section = this.sections.get(this.sectionKey(chunkX, chunkZ));
        final long chunkKey = CoordinateUtils.getChunkKey(chunkX, chunkZ);
        if (section != null && section.deadlines.containsKey(chunkKey)) {
            section.deadlines.put(chunkKey, System.nanoTime() + RETRY_NANOS);
            RegionCounters.RELEASE_RETRIES.increment();
        }
    }

    public void remove(final int chunkX, final int chunkZ) {
        final long key = this.sectionKey(chunkX, chunkZ);
        final Section section = this.sections.get(key);
        if (section == null) {
            return;
        }
        section.deadlines.remove(CoordinateUtils.getChunkKey(chunkX, chunkZ));
        if (section.deadlines.isEmpty()) {
            this.sections.remove(key);
        }
    }

    /** 從指定的 section 中，找出可能有區塊到期的。不需要持鎖。 */
    public LongArrayList dueSections(final LongIterator candidates, final long now) {
        final LongArrayList ret = new LongArrayList();
        while (candidates.hasNext()) {
            final long key = candidates.nextLong();
            final Section section = this.sections.get(key);
            if (section != null && now - section.earliest >= 0L) {
                ret.add(key);
            }
        }
        return ret;
    }

    /** 回傳到期的區塊，並重新計算這個 section 最早的期限。到期的區塊沒有處理完時，下次仍會回傳。 */
    public LongArrayList dueChunks(final long sectionKey, final long now) {
        final LongArrayList ret = new LongArrayList();
        final Section section = this.sections.get(sectionKey);
        if (section == null) {
            return ret;
        }
        long earliest = now + RETRY_NANOS;
        for (final Long2LongMap.Entry entry : section.deadlines.long2LongEntrySet()) {
            final long deadline = entry.getLongValue();
            if (now - deadline >= 0L) {
                ret.add(entry.getLongKey());
            } else if (deadline - earliest < 0L) {
                earliest = deadline;
            }
        }
        section.earliest = earliest;
        return ret;
    }
}
