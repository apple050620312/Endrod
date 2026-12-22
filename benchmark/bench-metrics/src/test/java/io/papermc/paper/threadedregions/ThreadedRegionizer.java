package io.papermc.paper.threadedregions;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** 測試替身：只有量測外掛用到的成員。 */
public final class ThreadedRegionizer {

    public final List<ThreadedRegion> regions = new CopyOnWriteArrayList<>();

    public void computeForAllRegionsUnsynchronised(final Consumer<? super ThreadedRegion> consumer) {
        this.regions.forEach(consumer);
    }

    public interface ThreadedRegionData {
    }

    public static final class ThreadedRegion {

        public final long id;
        public final ThreadedRegionizer regioniser;
        private final ThreadedRegionData data;

        public ThreadedRegion(final long id, final ThreadedRegionizer regioniser, final ThreadedRegionData data) {
            this.id = id;
            this.regioniser = regioniser;
            this.data = data;
        }

        public ThreadedRegionData getData() {
            return this.data;
        }
    }
}
