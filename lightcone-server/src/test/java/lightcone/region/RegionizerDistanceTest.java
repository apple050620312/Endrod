package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkLevel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 緩衝 2 個區塊（邊長 2、緩衝 1 個 section）時，區域的歸屬與分合的距離。 */
class RegionizerDistanceTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap(); // ChunkLevel 要用到區塊的產生步驟
    }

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

    /** 用沒有縮小時的分組器核對：玩家和這個距離以內載入的區塊一定是同一個區域，再多一個區塊就要看站在 section 的哪裡。 */
    @Test
    void originalReachMatchesTheRegionizerWithoutCompactRegions() {
        for (final int shift : new int[] {2, 3, 4}) {
            final int reach = CompactRegions.originalReach(2, shift);
            boolean always = true;
            for (int at = 0; at < 1 << shift; ++at) {
                assertTrue(inOneRegion(shift, at, reach), "分區 " + shift + " 位置 " + at);
                always &= inOneRegion(shift, at, reach + 1);
            }
            assertFalse(always, "分區 " + shift);
        }
        assertTrue(CompactRegions.originalReach(10, 31) > 1 << 20); // 設定得再大也不會溢位
    }

    /** 視距 2 的玩家在 {@code at}，相隔 {@code distance} 個區塊的地方有一個載入的區塊。 */
    private static boolean inOneRegion(final int shift, final int at, final int distance) {
        final ThreadedRegionizer<Data, Section> regions = new ThreadedRegionizer<>(8, 1.0 / 6.0, Math.max(1, 8 / (1 << shift)), 1, 1, shift, null, new Callbacks());
        final int around = ChunkLevel.RADIUS_AROUND_FULL_CHUNK;
        for (int x = -around - 3; x <= around + 3; ++x) {
            regions.addChunk(at + x, at);
        }
        for (int x = -around; x <= around; ++x) {
            regions.addChunk(at + distance + x, at);
        }
        return regions.getRegionAtUnsynchronised(at, at) == regions.getRegionAtUnsynchronised(at + distance, at);
    }
}
