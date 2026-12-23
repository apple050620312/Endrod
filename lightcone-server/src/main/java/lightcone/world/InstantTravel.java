package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.region.CompactRegions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** 判斷能不能在目前的 tick 直接傳送，不必排到下一個 tick。 */
public final class InstantTravel {

    private InstantTravel() {}

    /**
     * 實體與目的地都屬於目前區域，目的地的區塊也已經載入。
     *
     * <p>這時傳送只改變位置，實體不會離開世界，所以正在執行實體清單時也可以使用。範圍要和 {@link Entity#teleportAsync}
     * 判斷同一區域時相同：比較小會把實體移出世界，比較大則會讓能當場完成的傳送晚一個 tick。
     */
    public static boolean isPossible(final Entity entity, final ServerLevel level, final Vec3 to) {
        return !entity.isRemoved() && entity.valid && entity.level() == level
            && TickThread.isTickThreadFor(entity)
            && TickThread.isTickThreadFor(level, CoordinateUtils.getChunkX(to), CoordinateUtils.getChunkZ(to), CompactRegions.teleportReach(level))
            && level.areChunksLoadedForMove(entity.getBoundingBoxAt(to.x, to.y, to.z));
    }
}
