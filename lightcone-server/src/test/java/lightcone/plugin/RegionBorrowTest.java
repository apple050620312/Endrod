package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 借用區域期間，其他執行緒可能加入區塊而觸發合併。資料不可以遺失，用完後每個區域都要恢復執行。 */
class RegionBorrowTest {

    /** 每個區塊放一個記號，隨區域合併與分割移動。 */
    private static final class Data implements ThreadedRegionizer.ThreadedRegionData<Data, Section> {
        final Set<Long> marks = new HashSet<>();

        @Override
        public void split(final ThreadedRegionizer<Data, Section> regioniser, final Long2ReferenceOpenHashMap<ThreadedRegion<Data, Section>> into,
                          final ReferenceOpenHashSet<ThreadedRegion<Data, Section>> regions) {
            for (final long mark : this.marks) {
                into.get(key((int)mark >> SHIFT, (int)(mark >>> 32) >> SHIFT)).getData().marks.add(mark);
            }
        }

        @Override
        public void mergeInto(final ThreadedRegion<Data, Section> into) {
            into.getData().marks.addAll(this.marks);
            this.marks.clear();
        }
    }

    private static final class Section implements ThreadedRegionizer.ThreadedRegionSectionData {}

    private static final int SHIFT = 1;

    private static long key(final int x, final int z) {
        return x & 0xFFFFFFFFL | (long)z << 32;
    }

    private final Set<ThreadedRegion<Data, Section>> active = new HashSet<>();
    private final ThreadedRegionizer<Data, Section> regioniser = new ThreadedRegionizer<Data, Section>(1, 0.0, 1, 1, SHIFT, null,
        new ThreadedRegionizer.RegionCallbacks<Data, Section>() {
            @Override public Section createNewSectionData(final int x, final int z, final int shift) { return new Section(); }
            @Override public Data createNewData(final ThreadedRegion<Data, Section> region) { return new Data(); }
            @Override public void onRegionCreate(final ThreadedRegion<Data, Section> region) {}
            @Override public void onRegionDestroy(final ThreadedRegion<Data, Section> region) {}
            @Override public void onRegionActive(final ThreadedRegion<Data, Section> region) { RegionBorrowTest.this.active.add(region); }
            @Override public void onRegionInactive(final ThreadedRegion<Data, Section> region) { RegionBorrowTest.this.active.remove(region); }
            @Override public void preMerge(final ThreadedRegion<Data, Section> from, final ThreadedRegion<Data, Section> into) {}
            @Override public void preSplit(final ThreadedRegion<Data, Section> from, final List<ThreadedRegion<Data, Section>> into) {}
        });
    private final Set<Long> chunks = new HashSet<>();

    private ThreadedRegion<Data, Section> at(final int x, final int z) {
        return this.regioniser.getRegionAtUnsynchronised(x, z);
    }

    private ThreadedRegion<Data, Section> add(final int x, final int z) {
        this.regioniser.addChunk(x, z);
        this.chunks.add(key(x, z));
        final ThreadedRegion<Data, Section> region = this.at(x, z);
        region.getData().marks.add(key(x, z));
        return region;
    }

    private ThreadedRegionizer.Borrow borrow(final ThreadedRegion<Data, Section> region) {
        return this.regioniser.lightcone$tryBorrow(region);
    }

    @Test
    void 借用期間不會被合併() {
        final ThreadedRegion<Data, Section> a = this.add(0, 0);
        final ThreadedRegion<Data, Section> b = this.add(12, 0);
        assertEquals(ThreadedRegionizer.Borrow.TAKEN, this.borrow(b));
        assertFalse(b.tryMarkTicking(() -> false));
        this.add(6, 0);
        assertSame(b, this.at(12, 0));
        this.regioniser.lightcone$releaseBorrowed(b);
        assertSame(this.at(0, 0), this.at(12, 0));
        assertEquals(Set.of(this.at(0, 0)), this.active);
        assertEquals(this.chunks, this.at(0, 0).getData().marks);
        assertNotNull(a);
    }

    @Test
    void 等待合併的區域也可以借() {
        final ThreadedRegion<Data, Section> home = this.add(0, 0);
        assertTrue(home.tryMarkTicking(() -> false));
        final ThreadedRegion<Data, Section> waiting = this.add(4, 0);
        assertFalse(waiting == home);
        assertEquals(ThreadedRegionizer.Borrow.TAKEN, this.borrow(waiting));
        this.regioniser.lightcone$releaseBorrowed(waiting);
        assertFalse(this.active.contains(waiting));
        assertTrue(home.markNotTicking());
        assertSame(home, this.at(4, 0));
        assertEquals(this.chunks, home.getData().marks);
    }

    @Test
    void 被等待的區域先結束也不會遺失() {
        final ThreadedRegion<Data, Section> other = this.add(0, 0);
        assertTrue(other.tryMarkTicking(() -> false));
        final ThreadedRegion<Data, Section> waiting = this.add(4, 0);
        assertEquals(ThreadedRegionizer.Borrow.TAKEN, this.borrow(waiting));
        assertFalse(other.markNotTicking());
        assertSame(waiting, this.at(4, 0));
        this.regioniser.lightcone$releaseBorrowed(waiting);
        assertSame(other, this.at(4, 0));
        assertEquals(Set.of(other), this.active);
        assertEquals(this.chunks, other.getData().marks);
    }

    @Test
    void 背景執行緒保留的位置不能借() {
        final ThreadedRegionizer.SectionReservation<Data, Section> reservation = this.regioniser.tryReserveSection(1, 0);
        final ThreadedRegion<Data, Section> region = this.add(0, 0);
        assertEquals(ThreadedRegionizer.Borrow.RETRY, this.borrow(region));
        this.regioniser.releaseSection(reservation);
        assertEquals(ThreadedRegionizer.Borrow.TAKEN, this.borrow(region));
        this.regioniser.lightcone$releaseBorrowed(region);
        assertEquals(Set.of(region), this.active);
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8})
    void 隨機操作(final long seed) {
        final Random random = new Random(seed);
        final List<ThreadedRegion<Data, Section>> ticking = new ArrayList<>();
        final List<ThreadedRegion<Data, Section>> borrowed = new ArrayList<>();
        final Map<Long, ThreadedRegionizer.SectionReservation<Data, Section>> reserved = new HashMap<>();
        int merges = 0;
        for (int step = 0; step < 60_000; ++step) {
            final int x = random.nextInt(48);
            final int z = random.nextInt(12);
            final ThreadedRegion<Data, Section> region = this.at(x, z);
            switch (random.nextInt(10)) {
                case 0, 1 -> {
                    if (!this.chunks.contains(key(x, z))) {
                        this.add(x, z);
                    }
                }
                case 2, 3 -> {
                    if (this.chunks.remove(key(x, z))) {
                        assertTrue(region.getData().marks.remove(key(x, z)));
                        this.regioniser.removeChunk(x, z);
                    }
                }
                case 4 -> {
                    if (region != null && region.tryMarkTicking(() -> false)) {
                        ticking.add(region);
                    }
                }
                case 5 -> {
                    if (!ticking.isEmpty()) {
                        final ThreadedRegion<Data, Section> done = ticking.remove(random.nextInt(ticking.size()));
                        assertEquals(done.markNotTicking(), this.active.contains(done));
                    }
                }
                case 6 -> {
                    if (region != null && this.borrow(region) == ThreadedRegionizer.Borrow.TAKEN) {
                        borrowed.add(region);
                    }
                }
                case 7, 8 -> {
                    if (!borrowed.isEmpty()) {
                        this.regioniser.lightcone$releaseBorrowed(borrowed.remove(random.nextInt(borrowed.size())));
                    }
                }
                default -> {
                    final long section = key(x >> SHIFT, z >> SHIFT);
                    if (reserved.containsKey(section)) {
                        this.regioniser.releaseSection(reserved.remove(section));
                    } else {
                        final var reservation = this.regioniser.tryReserveSection(x >> SHIFT, z >> SHIFT);
                        if (reservation != null) {
                            reserved.put(section, reservation);
                        }
                    }
                }
            }
            for (final ThreadedRegion<Data, Section> held : borrowed) {
                assertFalse(held.tryMarkTicking(() -> false));
            }
            if (step % 500 == 499) {
                for (; !ticking.isEmpty(); ++merges) {
                    ticking.remove(random.nextInt(ticking.size())).markNotTicking();
                }
                while (!borrowed.isEmpty()) {
                    this.regioniser.lightcone$releaseBorrowed(borrowed.remove(random.nextInt(borrowed.size())));
                }
                reserved.values().forEach(this.regioniser::releaseSection);
                reserved.clear();
                this.verifyQuiet();
            }
        }
        assertTrue(merges > 0);
    }

    /** 沒有任何人在執行時：每個區域都可以執行，相鄰的 section 屬於同一個區域，記號不多不少。 */
    private void verifyQuiet() {
        final Set<ThreadedRegion<Data, Section>> all = new HashSet<>();
        this.regioniser.computeForAllRegionsUnsynchronised(all::add);
        assertEquals(all, this.active);
        final Set<Long> marks = new HashSet<>();
        for (final ThreadedRegion<Data, Section> region : all) {
            for (final long mark : region.getData().marks) {
                assertTrue(marks.add(mark));
                assertSame(region, this.at((int)mark, (int)(mark >>> 32)));
            }
            assertTrue(region.tryMarkTicking(() -> false));
        }
        assertEquals(this.chunks, marks);
        for (final ThreadedRegion<Data, Section> region : all) {
            region.markNotTicking();
        }
        for (int x = -4; x < 56; x += 2) {
            for (int z = -4; z < 20; z += 2) {
                final ThreadedRegion<Data, Section> region = this.at(x, z);
                final ThreadedRegion<Data, Section> next = this.at(x + 2, z);
                if (region != null && next != null) {
                    assertSame(region, next);
                }
            }
        }
    }
}
