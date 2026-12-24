package lightcone.metrics;

import ca.spottedleaf.common.time.TickData;
import io.canvasmc.canvas.region.RegionTickData.Frame;
import io.papermc.paper.threadedregions.TickRegionScheduler.RegionScheduleHandle;

/** 回答 Canvas 外掛 API 的區域負載。5 分鐘與 15 分鐘沒有逐 tick 的資料，由 {@link TickRateWindow} 計算。 */
public final class RegionTimes {

    private RegionTimes() {}

    private static TickData.TickReportData report(final RegionScheduleHandle handle, final Frame frame, final long now) {
        return switch (frame) {
            case _5_SECONDS -> handle.getTickReport5s(now);
            case _15_SECONDS -> handle.getTickReport15s(now);
            default -> handle.getTickReport1m(now);
        };
    }

    /** 每個 tick 的平均耗時（毫秒）。 */
    public static double mspt(final RegionScheduleHandle handle, final Frame frame, final long now) {
        return switch (frame) {
            case _5_MINUTES -> handle.lightcone$averageBusy(false, now) / 1.0E6;
            case _15_MINUTES -> handle.lightcone$averageBusy(true, now) / 1.0E6;
            default -> report(handle, frame, now).timePerTickData().segmentAll().average() / 1.0E6;
        };
    }

    public static double tps(final RegionScheduleHandle handle, final Frame frame, final long now) {
        return switch (frame) {
            case _5_MINUTES -> handle.getAverageTPS5m(now);
            case _15_MINUTES -> handle.getAverageTPS15m(now);
            default -> report(handle, frame, now).tpsData().segmentAll().average();
        };
    }

    /** 耗時佔全部時間的比例，1 代表忙滿。 */
    public static double utilization(final RegionScheduleHandle handle, final Frame frame, final long now) {
        return switch (frame) {
            case _5_MINUTES -> handle.lightcone$busyShare(false, now);
            case _15_MINUTES -> handle.lightcone$busyShare(true, now);
            default -> report(handle, frame, now).utilisation();
        };
    }
}
