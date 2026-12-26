package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import lightcone.config.LightConeConfig;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 分割或合併區域時，搬移資料丟出例外。沒有做完的話，新的區域沒有登記，附近再載入區塊時整台伺服器會停止。 */
class RegionBookkeepingTest {

    @TempDir
    Path dir;
    private boolean failing;
    private final Set<ThreadedRegion<Data, Section>> active = new HashSet<>();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void restore() throws Exception {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private void configure(final boolean finish) throws Exception {
        final Path file = this.dir.resolve(finish + ".yml");
        Files.writeString(file, "crash-protection:\n  finish-region-changes: " + finish + "\n");
        LightConeConfig.load(file);
    }

    private final class Data implements ThreadedRegionizer.ThreadedRegionData<Data, Section> {
        @Override
        public void split(final ThreadedRegionizer<Data, Section> regioniser, final Long2ReferenceOpenHashMap<ThreadedRegion<Data, Section>> into,
                          final ReferenceOpenHashSet<ThreadedRegion<Data, Section>> regions) {
            this.fail();
        }

        @Override
        public void mergeInto(final ThreadedRegion<Data, Section> into) {
            this.fail();
        }

        private void fail() {
            if (RegionBookkeepingTest.this.failing) {
                throw new NullPointerException("找不到實體的歸屬");
            }
        }
    }

    private record Section() implements ThreadedRegionizer.ThreadedRegionSectionData {}

    private final class Callbacks implements ThreadedRegionizer.RegionCallbacks<Data, Section> {
        @Override public Section createNewSectionData(final int sectionX, final int sectionZ, final int sectionShift) { return null; }
        @Override public Data createNewData(final ThreadedRegion<Data, Section> region) { return new Data(); }
        @Override public void onRegionCreate(final ThreadedRegion<Data, Section> region) {}
        @Override public void onRegionDestroy(final ThreadedRegion<Data, Section> region) {}
        @Override public void onRegionActive(final ThreadedRegion<Data, Section> region) { active.add(region); }
        @Override public void onRegionInactive(final ThreadedRegion<Data, Section> region) { active.remove(region); }
        @Override public void preMerge(final ThreadedRegion<Data, Section> from, final ThreadedRegion<Data, Section> into) {}
        @Override public void preSplit(final ThreadedRegion<Data, Section> from, final List<ThreadedRegion<Data, Section>> into) {}
    }

    /** 最後兩個分別是關閉與開啟 {@code regions.compact} 的分割方式。 */
    private List<ThreadedRegionizer<Data, Section>> both() {
        return List.of(
            new ThreadedRegionizer<>(8, 0.0, 1, 1, 1, 1, null, new Callbacks()),
            new ThreadedRegionizer<>(8, 0.0, 2, 1, 1, 1, null, new Callbacks()),
            new ThreadedRegionizer<>(8, 0.0, 2, 1, 2, 1, null, new Callbacks())
        );
    }

    /** 中間那一塊到兩邊的距離：緩衝剛好連起來，拿掉之後兩種分割方式都會分開。 */
    private static int half(final ThreadedRegionizer<?, ?> regions) {
        return 4 * regions.emptySectionCreateRadius;
    }

    /** 兩塊地相連成一個區域，中間卸載之後正要分開。 */
    private static <D extends ThreadedRegionizer.ThreadedRegionData<D, S>, S extends ThreadedRegionizer.ThreadedRegionSectionData>
        ThreadedRegion<D, S> aboutToSplit(final ThreadedRegionizer<D, S> regions) {
        regions.addChunk(0, 0);
        regions.addChunk(2 * half(regions), 0);
        regions.addChunk(half(regions), 0);
        final ThreadedRegion<D, S> region = regions.getRegionAtUnsynchronised(0, 0);
        assertSame(region, regions.getRegionAtUnsynchronised(2 * half(regions), 0));
        regions.removeChunk(half(regions), 0);
        assertTrue(region.tryMarkTicking(() -> false));
        return region;
    }

    @Test
    void 關閉時和Folia相同_分割失敗之後附近載入區塊會停止伺服器() throws Exception {
        this.configure(false);
        for (final ThreadedRegionizer<Data, Section> regions : this.both()) {
            final ThreadedRegion<Data, Section> region = aboutToSplit(regions);
            this.failing = true;
            assertThrows(NullPointerException.class, region::markNotTicking);
            this.failing = false;
            final IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> regions.addChunk(half(regions), 0));
            assertTrue(thrown.getMessage().startsWith("Expected to remove ThreadedRegion{"), thrown.getMessage());
            assertTrue(thrown.getMessage().endsWith("but removed null"), thrown.getMessage());
        }
    }

    @Test
    void 分割時資料搬移失敗仍登記並啟用新的區域() throws Exception {
        this.configure(true);
        for (final ThreadedRegionizer<Data, Section> regions : this.both()) {
            this.active.clear();
            final ThreadedRegion<Data, Section> region = aboutToSplit(regions);
            this.failing = true;
            region.markNotTicking();
            this.failing = false;
            final ThreadedRegion<Data, Section> left = regions.getRegionAtUnsynchronised(0, 0);
            final ThreadedRegion<Data, Section> right = regions.getRegionAtUnsynchronised(2 * half(regions), 0);
            assertNotSame(left, right);
            assertTrue(this.active.contains(left) && this.active.contains(right));
            assertEquals(2, count(regions));
            regions.addChunk(half(regions), 0);
            final ThreadedRegion<Data, Section> merged = regions.getRegionAtUnsynchronised(0, 0);
            assertSame(merged, regions.getRegionAtUnsynchronised(2 * half(regions), 0));
            assertEquals(1, count(regions));
            assertTrue(merged.tryMarkTicking(() -> false));
            merged.markNotTicking();
        }
    }

    @Test
    void 合併時資料搬移失敗仍做完合併() throws Exception {
        this.configure(true);
        for (final ThreadedRegionizer<Data, Section> regions : this.both()) {
            regions.addChunk(0, 0);
            regions.addChunk(2 * half(regions), 0);
            this.failing = true;
            regions.addChunk(half(regions), 0);
            this.failing = false;
            assertEquals(1, count(regions));
            final ThreadedRegion<Data, Section> merged = regions.getRegionAtUnsynchronised(0, 0);
            assertSame(merged, regions.getRegionAtUnsynchronised(2 * half(regions), 0));
            assertTrue(merged.tryMarkTicking(() -> false));
            merged.markNotTicking();
        }
    }

    /** 不管登記是怎麼不見的，區塊都交給接手的區域。 */
    @Test
    void 沒有登記的區域可以併入別的區域() throws Exception {
        this.configure(false);
        for (final ThreadedRegionizer<Data, Section> regions : this.both()) {
            this.configure(false);
            final ThreadedRegion<Data, Section> region = aboutToSplit(regions);
            this.failing = true;
            assertThrows(NullPointerException.class, region::markNotTicking);
            this.failing = false;
            this.configure(true);
            regions.addChunk(half(regions), 0);
            final ThreadedRegion<Data, Section> merged = regions.getRegionAtUnsynchronised(0, 0);
            assertNotNull(merged);
            assertSame(merged, regions.getRegionAtUnsynchronised(2 * half(regions), 0));
        }
    }

    private static int count(final ThreadedRegionizer<?, ?> regions) {
        final int[] ret = {0};
        regions.computeForAllRegions(ignored -> ++ret[0]);
        return ret[0];
    }
}
