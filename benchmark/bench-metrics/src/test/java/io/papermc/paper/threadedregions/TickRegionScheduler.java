package io.papermc.paper.threadedregions;

/** 測試替身：只有量測外掛用到的成員。 */
public final class TickRegionScheduler {

    private static final ThreadLocal<ThreadedRegionizer.ThreadedRegion> CURRENT = new ThreadLocal<>();

    private TickRegionScheduler() {
    }

    public static ThreadedRegionizer.ThreadedRegion getCurrentRegion() {
        return CURRENT.get();
    }

    public static void setCurrentRegion(final ThreadedRegionizer.ThreadedRegion region) {
        CURRENT.set(region);
    }
}
