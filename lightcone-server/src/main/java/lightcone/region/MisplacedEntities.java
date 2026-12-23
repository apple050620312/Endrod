package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import java.util.Collection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * 處理座標不屬於所在區域的實體。
 *
 * <p>實體存放在登記的區塊內，但座標可能因為移動途中丟出例外而指向別處。放著不管，下一次移動會再丟例外，
 * 非玩家的實體就會被當成錯誤而移除。
 */
public final class MisplacedEntities {

    private static final Logger LOGGER = LogUtils.getLogger();

    private MisplacedEntities() {}

    /** 由所在的區域在 tick 開始時呼叫。 */
    public static void recover(final ServerLevel world, final RegionizedWorldData data, final Collection<Entity> misplaced) {
        for (final Entity entity : misplaced) {
            if (entity.isRemoved() || !data.hasEntity(entity) || TickThread.isTickThreadFor(world, entity.chunkPosition())) {
                continue;
            }
            final int chunkX = entity.moonrise$getSectionX();
            final int chunkZ = entity.moonrise$getSectionZ();
            final Vec3 from = entity.position();
            if (TickThread.isTickThreadFor(world, chunkX, chunkZ)) {
                final Vec3 to = new Vec3(clampToChunk(from.x, chunkX), from.y, clampToChunk(from.z, chunkZ));
                entity.lightcone$pullBack(to);
                LOGGER.warn("{} {} 的座標 {} 不屬於所在的區域，已拉回 {}", entity.getClass().getSimpleName(), entity.getUUID(), from, to);
            } else {
                // 登記的區塊也不屬於這裡，碰它的任何狀態都不安全。只停止 tick，資料仍由登記的區塊負責儲存
                data.removeEntityTickingEntity(entity);
                LOGGER.error("{} {} 的座標 {} 與登記的區塊 {},{} 都不屬於所在的區域，已停止 tick", entity.getClass().getSimpleName(), entity.getUUID(), from, chunkX, chunkZ);
            }
        }
    }

    private static double clampToChunk(final double value, final int chunk) {
        final double min = chunk * 16.0;
        return Mth.clamp(value, min + 0.5, min + 15.5);
    }
}
