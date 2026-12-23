package lightcone.parallel;

import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/** 手動執行的簡單效能測試，不屬於單元測試。結果受同機其他工作影響，只能當參考。 */
final class ParallelPoolBenchmark {

    private static final OperatingSystemMXBean OS =
        (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private static final int SAMPLES = 60;

    private ParallelPoolBenchmark() {
    }

    public static void main(String[] args) throws InterruptedException {
        double stepsPerNano = calibrate();
        System.out.printf("開始前 CPU %.0f%%，每奈秒 %.2f 步%n", systemLoad(), stepsPerNano);

        int[][] cases = {{100, 100}, {1_000, 100}, {100, 5_000}, {1_000, 1_000}, {2_000, 5_000}, {200, 50_000}, {8_000, 2_000}};
        System.out.println("項目數 | 單項 ns | 工作者 | 直接迴圈 µs | 工作池 µs 中位數 | p95 | 加速比 | 呼叫者等待 µs | 平行比例");
        for (int workers : args.length > 0 ? Arrays.stream(args).mapToInt(Integer::parseInt).toArray() : new int[] {1, 2, 4, 8}) {
            ParallelPool pool = new ParallelPool(new ParallelConfig(workers, workers, 200_000L, 500_000L));
            OS.getCpuLoad();
            OS.getProcessCpuLoad();
            for (int[] c : cases) {
                measure(pool, workers, c[0], c[1], (int) Math.max(1, c[1] * stepsPerNano));
            }
            System.out.printf("%d 個工作者期間：系統 CPU %.0f%%，本程序 %.0f%%%n", workers, OS.getCpuLoad() * 100,
                OS.getProcessCpuLoad() * 100);
            pool.shutdown();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
        System.out.println("上限為 0，由呼叫者自己做完：");
        ParallelPool limited = new ParallelPool(new ParallelConfig(2, 2, 200_000L, 500_000L), 0);
        for (int[] c : cases) {
            measure(limited, 0, c[0], c[1], (int) Math.max(1, c[1] * stepsPerNano));
        }
        limited.shutdown();
        overhead();
        limitOverhead();
    }

    private static void measure(ParallelPool pool, int workers, int count, int nanos, int steps) {
        long[] results = new long[count];
        long[] expected = new long[count];
        IntConsumer task = i -> expected[i] = spin(i, steps);
        IntConsumer pooledTask = i -> results[i] = spin(i, steps);
        ParallelRegion region = new ParallelRegion("benchmark");
        WorkKind kind = new WorkKind("benchmark", nanos);
        long[] direct = new long[SAMPLES];
        long[] pooled = new long[SAMPLES];
        for (int i = 0; i < 20; i++) {
            pool.run(region, kind, count, pooledTask);
        }
        ParallelStats.Snapshot before = region.stats();
        // 交錯取樣並輪流先後，讓背景負載對兩者的影響相近。
        for (int s = 0; s < SAMPLES; s++) {
            boolean directFirst = (s & 1) == 0;
            if (directFirst) {
                direct[s] = timeDirect(count, task);
            }
            long start = System.nanoTime();
            pool.run(region, kind, count, pooledTask);
            pooled[s] = System.nanoTime() - start;
            if (!directFirst) {
                direct[s] = timeDirect(count, task);
            }
            if (!Arrays.equals(expected, results)) {
                throw new AssertionError("平行結果與直接迴圈不同");
            }
            Arrays.fill(results, 0);
        }
        ParallelStats.Snapshot after = region.stats();
        Arrays.sort(direct);
        Arrays.sort(pooled);
        double base = direct[SAMPLES / 2] / 1e3;
        double mine = pooled[SAMPLES / 2] / 1e3;
        System.out.printf("%d | %d | %d | %.1f | %.1f | %.1f | %.2f | %.1f | %.0f%%%n", count, nanos, workers,
            base, mine, pooled[SAMPLES * 95 / 100] / 1e3, base / mine,
            (after.waitNanos() - before.waitNanos()) / 1e3 / SAMPLES,
            100.0 * (after.parallelCalls() - before.parallelCalls()) / SAMPLES);
    }

    private static long timeDirect(int count, IntConsumer task) {
        long start = System.nanoTime();
        for (int i = 0; i < count; i++) {
            task.accept(i);
        }
        return System.nanoTime() - start;
    }

    /** 不該平行的工作：量單次呼叫多花多少時間。 */
    private static void overhead() {
        ParallelPool pool = new ParallelPool(ParallelConfig.withWorkers(1));
        ParallelRegion region = new ParallelRegion("benchmark");
        WorkKind kind = new WorkKind("benchmark", 1);
        com.sun.management.ThreadMXBean threads =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (int count : new int[] {1, 10, 100}) {
            long[] results = new long[count];
            IntConsumer task = i -> results[i] = spin(i, 4);
            int calls = 200_000;
            double direct = Double.MAX_VALUE;
            double pooled = Double.MAX_VALUE;
            long allocated = 0;
            for (int s = 0; s < 15; s++) {
                long start = System.nanoTime();
                for (int c = 0; c < calls; c++) {
                    for (int i = 0; i < count; i++) {
                        task.accept(i);
                    }
                }
                long middle = System.nanoTime();
                long bytes = threads.getCurrentThreadAllocatedBytes();
                for (int c = 0; c < calls; c++) {
                    pool.run(region, kind, count, task);
                }
                allocated = threads.getCurrentThreadAllocatedBytes() - bytes;
                pooled = Math.min(pooled, (double) (System.nanoTime() - middle) / calls);
                direct = Math.min(direct, (double) (middle - start) / calls);
            }
            System.out.printf("小工作量 %d 項：直接迴圈 %.0f ns，工作池 %.0f ns，多 %.0f ns，每次配置 %.2f bytes%n",
                count, direct, pooled, pooled - direct, (double) allocated / calls);
        }
        pool.shutdown();
    }

    /** 排程器每執行一個區域會調整上限兩次，量這一對呼叫的成本。 */
    private static void limitOverhead() {
        ParallelPool pool = new ParallelPool(ParallelConfig.withWorkers(1));
        int pairs = 1_000_000;
        double best = Double.MAX_VALUE;
        for (int s = 0; s < 15; s++) {
            long start = System.nanoTime();
            for (int i = 0; i < pairs; i++) {
                pool.adjustWorkerLimit(-1);
                pool.adjustWorkerLimit(1);
            }
            best = Math.min(best, (double) (System.nanoTime() - start) / pairs);
        }
        System.out.printf("沒有批次時，調整上限一對呼叫 %.1f ns%n", best);
        pool.shutdown();
    }

    private static double calibrate() {
        long sink = 0;
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 200; i++) {
            long start = System.nanoTime();
            sink += spin(i, 500_000);
            best = Math.min(best, System.nanoTime() - start);
        }
        if (sink == 42) {
            System.out.println();
        }
        return 500_000.0 / best;
    }

    private static double systemLoad() throws InterruptedException {
        OS.getCpuLoad();
        Thread.sleep(1_000);
        return OS.getCpuLoad() * 100;
    }

    private static long spin(long value, int steps) {
        for (int i = 0; i < steps; i++) {
            value = value * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L;
        }
        return value;
    }
}
