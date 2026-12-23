package lightcone.region;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;

/**
 * 一個區域上次計算的生怪數量，不可變。生怪上限以整個世界計算，所以每個區域加上其他區域上次發布的結果。
 *
 * <p>設定成「每位玩家各自計算上限」（預設）時不需要全世界的數量，不會用到。
 */
public record SpawnCounts(int chunks, int[] mobs) {

    public static final SpawnCounts EMPTY = new SpawnCounts(0, new int[MobCategory.values().length]);

    public static SpawnCounts of(final int chunks, final Object2IntMap<MobCategory> counts) {
        final int[] mobs = new int[EMPTY.mobs.length];
        for (final Object2IntMap.Entry<MobCategory> entry : counts.object2IntEntrySet()) {
            mobs[entry.getKey().ordinal()] = entry.getIntValue();
        }
        return new SpawnCounts(chunks, mobs);
    }

    /** 發布目前區域的數量，回傳其他區域的總和。 */
    public static SpawnCounts exchange(final ServerLevel level, final SpawnCounts counts) {
        final TickRegions.TickRegionData own = TickRegionScheduler.getCurrentRegion().getData();
        own.lightcone$spawnCounts = counts;
        final SpawnCounts[] total = {EMPTY};
        level.regioniser.computeForAllRegionsUnsynchronised(region -> {
            if (region.getData() != own) {
                total[0] = sum(total[0], region.getData().lightcone$spawnCounts);
            }
        });
        return total[0];
    }

    /** 任一邊是 null 代表還沒計算過。 */
    public static SpawnCounts sum(final SpawnCounts a, final SpawnCounts b) {
        return a == null ? b : b == null ? a : a.plus(b);
    }

    private SpawnCounts plus(final SpawnCounts other) {
        final int[] sum = this.mobs.clone();
        for (int i = 0; i < sum.length; ++i) {
            sum[i] += other.mobs[i];
        }
        return new SpawnCounts(this.chunks + other.chunks, sum);
    }

    public int count(final MobCategory category) {
        return this.mobs[category.ordinal()];
    }
}
