package lightcone.command;

import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Arrays;
import java.util.stream.LongStream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

/** 各區域的 tick 耗時。 */
public final class TickTimes {

    private TickTimes() {}

    /** @return 最近 5 秒平均最慢的區域，由小到大排列，單位是奈秒；至少有一筆 */
    public static long[] slowest(final MinecraftServer server) {
        final long now = System.nanoTime();
        final long[][] worst = {samples(RegionizedServer.getGlobalTickData(), now)};
        for (final ServerLevel level : server.getAllLevels()) {
            level.regioniser.computeForAllRegionsUnsynchronised(region -> {
                final long[] samples = samples(region.getData().getRegionSchedulingHandle(), now);
                if (LongStream.of(samples).average().orElse(0.0) > LongStream.of(worst[0]).average().orElse(0.0)) {
                    worst[0] = samples;
                }
            });
        }
        final long[] result = worst[0].length == 0 ? new long[1] : worst[0];
        Arrays.sort(result);
        return result;
    }

    private static long[] samples(final TickRegionScheduler.RegionScheduleHandle handle, final long now) {
        final var report = handle.getTickReport5s(now);
        return report == null ? new long[0] : report.timePerTickData().rawData().clone();
    }
}
