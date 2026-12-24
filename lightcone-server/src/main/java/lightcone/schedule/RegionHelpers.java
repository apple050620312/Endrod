package lightcone.schedule;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.function.IntConsumer;
import lightcone.config.LightConeConfig;
import lightcone.parallel.ParallelConfig;
import lightcone.parallel.ParallelPool;
import lightcone.parallel.ParallelRegion;
import lightcone.parallel.ParallelStats;
import lightcone.parallel.WorkKind;

/**
 * 全伺服器共用的輔助執行緒。
 *
 * <p>正在執行區域的執行緒加上正在幫忙的輔助執行緒，總數不超過 tick 執行緒數：每條執行緒開始執行區域時
 * 收回一個名額，結束時歸還。輔助執行緒做完手上的小包才會停，所以會短暫超出，最長是一個小包的時間。
 */
public final class RegionHelpers {

    /** {@code null} 代表設定關閉。只在排程器建立時設定一次，早於第一個 tick。 */
    private static volatile ParallelPool pool;

    private RegionHelpers() {}

    public static void start(final int tickThreads) {
        final LightConeConfig.Parallel config = LightConeConfig.get().parallel;
        if (pool != null || !config.enabled()) {
            return;
        }
        // 至少有一條執行緒是正在執行區域的那條，所以輔助執行緒最多是總數減一。
        final int available = Math.max(0, tickThreads - 1);
        final int helpers = config.maxHelpers() < 0 ? available : Math.min(config.maxHelpers(), available);
        pool = new ParallelPool(ParallelConfig.withWorkers(helpers), tickThreads);
    }

    /** 開始執行區域，包括全域區域與 tick 之間的工作。必須和 {@link #regionEnd()} 成對。 */
    public static void regionStart() {
        final ParallelPool pool = RegionHelpers.pool;
        if (pool != null) {
            pool.adjustWorkerLimit(-1);
        }
    }

    public static void regionEnd() {
        final ParallelPool pool = RegionHelpers.pool;
        if (pool != null) {
            pool.adjustWorkerLimit(1);
        }
    }

    public static boolean isEnabled() {
        return pool != null;
    }

    /**
     * 由正在執行區域的執行緒呼叫，全部完成才返回。
     *
     * <p>期間連呼叫者自己也不再擁有區域，因此有檢查執行緒的寫入都會失敗。{@code task} 只能直接讀欄位，
     * 需要檢查執行緒才能取得的資料要在呼叫前準備好。
     */
    public static void compute(final ParallelRegion region, final WorkKind kind, final int count, final IntConsumer task) {
        final TickRegionScheduler.ReadOnlyPhase phase = TickRegionScheduler.lightcone$enterReadOnly();
        try {
            pool.run(region, kind, count, task);
        } finally {
            phase.close();
        }
    }

    /** 目前大約有幾條輔助執行緒可以幫忙。 */
    public static int available() {
        final ParallelPool pool = RegionHelpers.pool;
        return pool == null ? 0 : pool.availableHelpers();
    }

    /** 依過去的耗時估計，這麼多項目是否值得分給輔助執行緒。 */
    public static boolean isWorthwhile(final WorkKind kind, final int count) {
        final ParallelPool pool = RegionHelpers.pool;
        return pool != null && pool.isWorthwhile(kind, count);
    }

    public static ParallelStats.Snapshot stats() {
        final ParallelPool pool = RegionHelpers.pool;
        return pool == null ? null : pool.stats();
    }

    /** 之後的計算都由呼叫者自己依序做完。 */
    public static void shutdown() {
        final ParallelPool pool = RegionHelpers.pool;
        if (pool != null) {
            pool.shutdown();
        }
    }
}
