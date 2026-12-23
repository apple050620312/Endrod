package io.github.apple050620312.lightcone.benchmark.metrics;

import com.sun.management.ThreadMXBean;
import io.github.apple050620312.lightcone.benchmark.metrics.server.RegionSourceAccess;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

/** 量測熱路徑每次呼叫的時間與配置量。用 {@code :bench-metrics:hotPathCost} 執行。 */
public final class HotPathCost {

    private static final int CALLS = 20_000;
    private static final int ROUNDS = 4_000;

    private static volatile long sink;

    private HotPathCost() {
    }

    public static void main(final String[] arguments) {
        final PlayerCounter[] counters = new PlayerCounter[1024];
        Arrays.setAll(counters, i -> new PlayerCounter("b" + i, System::nanoTime));
        final RegionSource source = RegionSourceAccess.insideRegion();
        measure("玩家計數（1024 位輪流）", null, i -> counters[i & 1023].onTick(1L, i, i));
        measure("查詢目前的 region", null, i -> consume(source.currentRegionKey()));
        measure("玩家每個 tick 合計", null, i -> counters[i & 1023].onTick(source.currentRegionKey(), i, i));
        final TickLog log = new TickLog();
        final Runnable drain = () -> log.drain((key, end, duration) -> { });
        measure("region tick 紀錄", drain, i -> log.record(1L, i, i));
        measure("region 每個 tick 合計（含讀時鐘）", drain,
            i -> log.record(source.currentRegionKey(), System.nanoTime(), i));
        if (log.overflow() != 0L) {
            throw new IllegalStateException("緩衝已滿，數字不可信");
        }
    }

    /** 讓 JIT 不能把沒有用到的結果省略。 */
    private static void consume(final long value) {
        if (value == 42L) {
            sink = value;
        }
    }

    @FunctionalInterface
    private interface Call {
        void run(int index);
    }

    private static void measure(final String name, final Runnable between, final Call call) {
        final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        final long[] nanos = new long[ROUNDS];
        long allocated = 0L;
        for (int round = -ROUNDS; round < ROUNDS; ++round) { // 前一半是暖機
            final long bytes = threads.getCurrentThreadAllocatedBytes();
            final long start = System.nanoTime();
            for (int i = 0; i < CALLS; ++i) {
                call.run(i);
            }
            final long elapsed = System.nanoTime() - start;
            if (round >= 0) {
                nanos[round] = elapsed;
                allocated += threads.getCurrentThreadAllocatedBytes() - bytes;
            }
            if (between != null) {
                between.run();
            }
        }
        Arrays.sort(nanos);
        System.out.printf("%s：中位數 %.1f ns，P99 %.1f ns，配置 %.4f bytes%n", name,
            nanos[ROUNDS / 2] / (double) CALLS, nanos[ROUNDS * 99 / 100] / (double) CALLS,
            allocated / ((double) ROUNDS * CALLS));
    }
}
