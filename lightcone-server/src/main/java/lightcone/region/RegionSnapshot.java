package lightcone.region;

import io.papermc.paper.threadedregions.TickRegions;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * 診斷用的區域概況。數字來自各區域自己的統計，讀取時可能差一個 tick。
 *
 * @param id 區域編號，合併或分割後會改變
 * @param center 中心區塊，區域剛清空時為 {@code null}
 * @param sections 擁有的 section 數，包含緩衝
 * @param chunks 計入切區的區塊數
 */
public record RegionSnapshot(long id, ChunkPos center, int sections, int chunks, int players, int entities) {

    /** 可以從任何執行緒呼叫。會短暫持有分組器的讀取鎖，不要每個 tick 都呼叫。 */
    public static List<RegionSnapshot> of(final ServerLevel world) {
        final List<RegionSnapshot> ret = new ArrayList<>();
        world.regioniser.computeForAllRegionsUnsynchronised(region -> {
            final TickRegions.RegionStats stats = region.getData().getRegionStats();
            ret.add(new RegionSnapshot(region.id, region.getCenterChunk(), region.getOwnedSections().size(),
                stats.getChunkCount(), stats.getPlayerCount(), stats.getEntityCount()));
        });
        return ret;
    }
}
