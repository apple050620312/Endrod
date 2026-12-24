package lightcone.metrics;

import com.google.common.collect.Lists;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler.RegionScheduleHandle;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.List;
import net.minecraft.server.MinecraftServer;

/** 核心呼叫計量功能的入口。 */
public final class Metrics {

    private static final ServerTps SERVER = new ServerTps();

    private Metrics() {}

    /**
     * 全域區域的 tick 結尾呼叫。
     *
     * @return 這個 tick 的全伺服器耗時，定義見 {@link ServerTps#busyNanos}
     */
    public static long globalTick(final MinecraftServer server) {
        final long now = System.nanoTime();
        final List<TickMeter> players = Lists.transform(server.getPlayerList().getPlayers(), player -> player.connection.lightcone$tickMeter);
        SERVER.tick(now, players);
        final long busy = ServerTps.busyNanos(players, RegionizedServer.getGlobalTickData().lightcone$lastTickNanos());
        server.lightcone$addTickTime(now, busy);
        return busy;
    }

    /**
     * API 查詢 TPS 與 tick 耗時的對象。在區域執行緒上是自己的區域，其他執行緒與全域區域是全伺服器。
     *
     * @return 全伺服器時是 null
     */
    public static RegionScheduleHandle visibleRegion() {
        if (TickRegionScheduler.getCurrentTickingTask() instanceof RegionScheduleHandle handle) {
            return handle.region == null ? null : handle;
        }
        // 關閉伺服器的執行緒沒有正在執行的 tick，但可能正在處理某個區域
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        return region == null ? null : region.getData().getRegionSchedulingHandle();
    }

    /** 1、5、15 分鐘的全伺服器 TPS，任何執行緒都可以呼叫。 */
    public static double[] serverTps() {
        return new double[] {SERVER.average(60), SERVER.average(5 * 60), SERVER.average(15 * 60)};
    }
}
