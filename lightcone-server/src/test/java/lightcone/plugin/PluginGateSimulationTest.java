package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** 用隨機情境核對物品守恆、擁有權、停住與死鎖。大量測試直接執行 {@link #main}。 */
class PluginGateSimulationTest {

    /** 會卡死的版本每個種子都要等逾時，找到幾個就夠了。 */
    private static final int MAX_FAILURES = Integer.getInteger("lightcone.simulation.maxFailures", Integer.MAX_VALUE);

    /** 要不要加入標示支援、卻會在事件途中要求別的區域的外掛。 */
    private static final ThreadLocal<Boolean> NATIVES = ThreadLocal.withInitial(() -> Boolean.getBoolean("lightcone.simulation.natives"));

    /** 預先要求獨占的人會不會中途放棄。 */
    private static final ThreadLocal<Boolean> QUITTERS = ThreadLocal.withInitial(() -> Boolean.getBoolean("lightcone.simulation.quitters"));

    static final class Totals {
        final Map<String, Integer> failures = new TreeMap<>();
        final Map<String, String> examples = new TreeMap<>();
        int seeds;
        int interrupted;
        int seedsWithHandoff;
        long lateWakes;
        long lent;
        long quits;
        final long[] counts = new long[14];

        void fail(String kind, String detail) {
            failures.merge(kind, 1, Integer::sum);
            examples.putIfAbsent(kind, detail);
        }

        int failed() {
            return failures.values().stream().mapToInt(Integer::intValue).sum();
        }

        @Override
        public String toString() {
            double handlers = Math.max(1, counts[0]) / 1000.0;
            return seeds + " 個種子，核心失敗 " + failed() + " " + failures + "，外掛狀態被插隊 " + interrupted + "，因為鎖而讓行的種子 "
                + seedsWithHandoff + "，呼叫 " + counts[0] + "／臨時獨占 " + counts[1] + "（其中跟著被碰過的對象 " + counts[6]
                + "，仍有區域不能碰 " + counts[10] + "）／預先獨占 " + counts[2] + "／先取得權杖 " + counts[7] + "／讓醒來的人前進 " + counts[3] + "／鎖循環轉移 "
                + counts[4] + "（可能改到一半 " + counts[8] + "）／讓對方往下走 " + counts[12] + "／等過鎖後照舊寫回 " + counts[13] + "／例外 " + counts[5] + "／核心放棄的操作 " + counts[11] + "，靠期限醒來 " + lateWakes
                + String.format("；每千次呼叫臨時獨占 %.1f 次，其中被碰過 %.1f 次，每次平均等 %.1f µs",
                    counts[1] / handlers, counts[6] / handlers, counts[9] / 1000.0 / Math.max(1, counts[1]));
        }
    }

    static Totals simulate(long from, int seeds, boolean real, boolean locks, int workers, int sections, int ticks) {
        Totals totals = new Totals();
        for (long seed = from; seed < from + seeds && totals.failed() < MAX_FAILURES; seed++) {
            totals.seeds++;
            SimulatedThreads threads = real ? new SimulatedThreads.Real() : new SimulatedThreads.Deterministic(seed);
            GateConfig config = real
                ? new GateConfig(seed % 3 * 5_000, 100_000, seed % 2 == 0 ? 100_000 : 3_000_000, 300_000, 4_000_000_000L, 0)
                : new GateConfig(20_000, 1_000_000, seed % 2 == 0 ? 1_000_000 : 30_000_000, new long[] {3_000, 60_000, 5_000_000}[(int) (seed % 3)], Long.MAX_VALUE / 2, 0);
            SimulatedWorld world = new SimulatedWorld(threads, config, seed, locks, workers, sections, 6, ticks);
            world.natives = NATIVES.get();
            world.quitters = QUITTERS.get();
            threads.run();
            long[] counts = new long[14];
            for (GateStats.Snapshot s : world.gate.stats().values()) {
                counts[0] += s.calls();
                counts[1] += s.borrows();
                counts[2] += s.reserves();
                counts[3] += s.advances();
                counts[4] += s.lockHandoffs();
                counts[5] += s.conflicts();
                counts[6] += s.followBorrows();
                counts[7] += s.holds();
                counts[8] += s.halfDone();
                counts[9] += s.borrowWaitNanos();
                counts[10] += s.stuckFollows();
                counts[12] += s.lockPasses();
            }
            counts[11] = world.abandoned.get();
            counts[13] = world.writesAfterLock.get();
            for (int i = 0; i < counts.length; i++) {
                totals.counts[i] += counts[i];
            }
            boolean handoff = counts[3] + counts[4] + counts[12] > 0;
            totals.seedsWithHandoff += handoff ? 1 : 0;
            totals.lent += world.lent.get();
            totals.quits += world.quits.get();
            if (threads instanceof SimulatedThreads.Deterministic d) {
                totals.lateWakes += d.lateWakes;
            }
            if (!locks && counts[3] + counts[4] + counts[5] > 0) {
                totals.fail("沒有鎖卻讓行或丟例外", "種子 " + seed + " " + java.util.Arrays.toString(counts));
            }
            String error = threads.failure != null ? threads.failure : world.coreError();
            String plugin = error == null ? world.pluginError() : null;
            if (error != null) {
                int colon = error.indexOf('：');
                totals.fail(colon < 0 ? error.split(" ")[0] : error.substring(0, colon), "種子 " + seed + " " + error);
            } else if (plugin != null) {
                totals.interrupted++;
                if (!handoff) {
                    totals.fail("沒有鎖循環卻被插隊", "種子 " + seed + " " + plugin);
                }
            }
        }
        return totals;
    }

    private static void verify(boolean real, boolean locks, int seeds) {
        Totals totals = simulate(1, seeds, real, locks, 3, 14, 60);
        assertEquals(0, totals.failed(), () -> totals + "\n" + totals.examples);
        if (!real && !locks) {
            assertEquals(0, totals.lateWakes, "沒有鎖時，每次等待都應該由歸還的人喚醒");
        }
    }

    private static void verifyNatives(boolean real, boolean locks, int seeds) {
        NATIVES.set(true);
        try {
            Totals totals = simulate(1, seeds, real, locks, 3, 14, 60);
            assertEquals(0, totals.failed(), () -> totals + "\n" + totals.examples);
            assertTrue(totals.lent > seeds, "幾乎沒有測到：" + totals.lent);
        } finally {
            NATIVES.remove();
        }
    }

    @Test
    void nativePluginsBorrowingInTheMiddleOfAnOperation() {
        verifyNatives(false, false, 300);
    }

    @Test
    void nativePluginsBorrowingWithLocks() {
        verifyNatives(false, true, 500);
    }

    @Test
    void nativePluginsBorrowingOnRealThreads() {
        verifyNatives(true, true, 30);
    }

    @Test
    void givingUpBeforeEveryoneStops() {
        verifyQuitters(false, false, 300);
    }

    @Test
    void givingUpWithLocks() {
        verifyQuitters(false, true, 500);
    }

    @Test
    void givingUpOnRealThreads() {
        verifyQuitters(true, true, 30);
    }

    private static void verifyQuitters(boolean real, boolean locks, int seeds) {
        QUITTERS.set(true);
        try {
            Totals totals = simulate(1, seeds, real, locks, 3, 14, 60);
            assertEquals(0, totals.failed(), () -> totals + "\n" + totals.examples);
            assertTrue(real || totals.quits > seeds, "幾乎沒有測到：" + totals.quits + "／" + totals.counts[2]);
        } finally {
            QUITTERS.remove();
        }
    }

    @Test
    void replayableSchedule() {
        verify(false, false, 300);
    }

    @Test
    void replayableScheduleWithLocks() {
        verify(false, true, 500);
    }

    @Test
    void realThreadsWithLocks() {
        verify(true, true, 30);
    }

    /** 參數：起始種子 個數 det|real 有無鎖 tick 執行緒數 section 數 tick 數。 */
    public static void main(String[] args) {
        long start = System.nanoTime();
        Totals totals = simulate(Long.parseLong(args[0]), Integer.parseInt(args[1]), args[2].equals("real"),
            Boolean.parseBoolean(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]), Integer.parseInt(args[6]));
        System.out.printf("%s | %s | %.1f 秒%n", String.join(" ", args), totals, (System.nanoTime() - start) / 1e9);
        totals.examples.forEach((kind, text) ->
            System.out.println("   [" + kind + "] " + text.substring(0, Math.min(text.length(), 3000))));
        System.exit(0);
    }
}
