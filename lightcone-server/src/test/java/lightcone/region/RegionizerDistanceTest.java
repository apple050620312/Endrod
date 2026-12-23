package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 緩衝 2 個區塊（邊長 2、緩衝 1 個 section）時，區域的歸屬與分合的距離。 */
class RegionizerDistanceTest {

    private static final class Data implements ThreadedRegionizer.ThreadedRegionData<Data, Section> {
        @Override
        public void split(final ThreadedRegionizer<Data, Section> regioniser, final Long2ReferenceOpenHashMap<ThreadedRegion<Data, Section>> into,
                          final ReferenceOpenHashSet<ThreadedRegion<Data, Section>> regions) {}

        @Override
        public void mergeInto(final ThreadedRegion<Data, Section> into) {}
    }

    private record Section() implements ThreadedRegionizer.ThreadedRegionSectionData {}

    private static final class Callbacks implements ThreadedRegionizer.RegionCallbacks<Data, Section> {
        @Override public Section createNewSectionData(final int sectionX, final int sectionZ, final int sectionShift) { return null; }
        @Override public Data createNewData(final ThreadedRegion<Data, Section> region) { return new Data(); }
        @Override public void onRegionCreate(final ThreadedRegion<Data, Section> region) {}
        @Override public void onRegionDestroy(final ThreadedRegion<Data, Section> region) {}
        @Override public void onRegionActive(final ThreadedRegion<Data, Section> region) {}
        @Override public void onRegionInactive(final ThreadedRegion<Data, Section> region) {}
        @Override public void preMerge(final ThreadedRegion<Data, Section> from, final ThreadedRegion<Data, Section> into) {}
        @Override public void preSplit(final ThreadedRegion<Data, Section> from, final List<ThreadedRegion<Data, Section>> into) {}
    }

    private static ThreadedRegionizer<Data, Section> create(final int buffer) {
        return new ThreadedRegionizer<>(8, 0.0, buffer, 1, 1, 1, null, new Callbacks());
    }

    /** 執行中的區域在 tick 途中不會失去 section，也不會多出來；多出的緩衝要等 tick 結束才併進來。 */
    @Test
    void chunksLoadedDuringTheTickBelongToTheRunningRegion() {
        final ThreadedRegionizer<Data, Section> regions = create(1);
        regions.addChunk(0, 0);
        final ThreadedRegion<Data, Section> region = regions.getRegionAtUnsynchronised(0, 0);
        assertTrue(region.tryMarkTicking(() -> false));
        regions.addChunk(2, 0);
        assertSame(region, regions.getRegionAtUnsynchronised(2, 0));
        assertNotSame(region, regions.getRegionAtUnsynchronised(4, 0)); // 所以判斷牆時不可以看周圍
        regions.removeChunk(0, 0);
        assertSame(region, regions.getRegionAtUnsynchronised(0, 0));
        region.markNotTicking();
        assertSame(regions.getRegionAtUnsynchronised(2, 0), regions.getRegionAtUnsynchronised(4, 0));
    }

    /** 兩邊載入的區塊之間至少隔著各自的緩衝與一個空的 section，不會同時碰到同一個區塊。 */
    @Test
    void loadedChunksOfSeparateRegionsStayApart() {
        for (int distance = 1; distance < 16; ++distance) {
            final ThreadedRegionizer<Data, Section> regions = create(1);
            regions.addChunk(1, 0);
            regions.addChunk(1 + distance, 0);
            final boolean apart = regions.getRegionAtUnsynchronised(1, 0) != regions.getRegionAtUnsynchronised(1 + distance, 0);
            assertEquals(distance >= 7, apart, "距離 " + distance);
        }
    }

    @Test
    void splitsAsSoonAsRegionsWouldNotMerge() {
        for (final int buffer : new int[] {1, 4}) {
            final int apart = 2 * (2 * buffer + 2); // 緩衝之間剛好隔一個 section
            final ThreadedRegionizer<Data, Section> regions = create(buffer);
            regions.addChunk(0, 0);
            regions.addChunk(apart, 0);
            assertNotSame(regions.getRegionAtUnsynchronised(0, 0), regions.getRegionAtUnsynchronised(apart, 0));
            regions.addChunk(apart - 2, 0);
            assertSame(regions.getRegionAtUnsynchronised(0, 0), regions.getRegionAtUnsynchronised(apart, 0));
            regions.removeChunk(apart - 2, 0);
            final ThreadedRegion<Data, Section> merged = regions.getRegionAtUnsynchronised(0, 0);
            assertTrue(merged.tryMarkTicking(() -> false));
            merged.markNotTicking();
            assertNotSame(regions.getRegionAtUnsynchronised(0, 0), regions.getRegionAtUnsynchronised(apart, 0));
        }
    }
}
