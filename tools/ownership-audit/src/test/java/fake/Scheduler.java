package fake;

import fakeapi.Regions;

public final class Scheduler {
    public static void tickTask(final Object task) {}

    public static void region(final String region) {
        Regions.CURRENT.set(region);
    }

    public static void lock() {}

    public static void unlock() {}

    public static void removed(final Thing thing) {}

    public static void published() {}

    public static void phaseStart() {}

    public static void phaseEnd() {}

    public static void switched(final String region) {
        Regions.CURRENT.set(region);
    }

    public static void unitEnd() {}

    public static void await(final Object state, final Runnable whileWaiting) {
        whileWaiting.run();
    }

    public static void tick(final String region, final Runnable work) {
        tickTask("tick");
        region(region);
        try {
            work.run();
        } finally {
            tickTask(null);
            region(null);
        }
    }
}
