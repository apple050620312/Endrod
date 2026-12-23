package io.github.apple050620312.lightcone.benchmark.metrics.server;

import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.List;
import org.bukkit.craftbukkit.CraftWorld;

/** 讓成本量測能取得真正的實作，目前執行緒視為正在 tick 第三個世界的 region。 */
public final class RegionSourceAccess {

    private RegionSourceAccess() {
    }

    public static RegionSource insideRegion() {
        final List<CraftWorld> worlds = List.of(new CraftWorld(), new CraftWorld(), new CraftWorld());
        TickRegionScheduler.setCurrentRegion(new ThreadedRegionizer.ThreadedRegion(5L,
            worlds.getLast().getHandle().regioniser,
            new TickRegions.TickRegionData(0L, new TickRegions.RegionStats(0, 0, 0))));
        return RegionSources.threaded("papermc:folia", worlds);
    }
}
