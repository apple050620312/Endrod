package lightcone.plugin;

import io.papermc.paper.threadedregions.TickRegionScheduler.RegionScheduleHandle;
import lightcone.metrics.Metrics;

/** 排隊執行的外掛以為只有一個主執行緒，查詢 TPS 與 tick 耗時時看到全伺服器的數值。 */
public final class GlobalView {

    private GlobalView() {}

    /** @return 要顯示哪個區域的數值；全伺服器時是 null */
    public static RegionScheduleHandle region() {
        return PluginCalls.usesGlobalTick() ? null : Metrics.visibleRegion();
    }
}
