package io.github.apple050620312.lightcone.benchmark.metrics.server;

import io.github.apple050620312.lightcone.benchmark.metrics.RegionKeys;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSourceException;
import java.util.List;
import org.bukkit.Server;
import org.bukkit.World;

/** 沒有 region 的伺服器：永遠只有一個，只用公開 API。 */
final class PaperRegionSource implements RegionSource {

    private final Server server;
    private final List<World> worlds;

    PaperRegionSource(final Server server, final List<World> worlds) {
        this.server = server;
        this.worlds = worlds;
    }

    @Override
    public String kind() {
        return "paper";
    }

    @Override
    public long currentRegionKey() {
        return RegionKeys.SERVER;
    }

    @Override
    public void snapshot(final Visitor visitor) {
        try {
            int entities = 0;
            int chunks = 0;
            for (final World world : this.worlds) {
                entities += world.getEntityCount();
                chunks += world.getChunkCount();
            }
            visitor.visit(RegionKeys.SERVER, this.server.getCurrentTick(), this.server.getOnlinePlayers().size(),
                entities, chunks);
        } catch (final RuntimeException e) {
            throw new RegionSourceException("讀取伺服器狀態失敗：" + e, e);
        }
    }
}
