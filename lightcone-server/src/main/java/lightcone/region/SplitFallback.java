package lightcone.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import java.util.concurrent.TimeUnit;
import lightcone.config.LightConeConfig;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

/**
 * 區域分割時，替找不到 section 的資料決定歸屬。
 *
 * <p>分割途中原區域已經失效，這時丟出例外會讓整台伺服器停止，所以一律找得到歸屬，並記錄原因。
 * 呼叫時持有分組器的寫入鎖，不可以取得其他鎖或等待。
 */
public final class SplitFallback {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LOGS = new RateLimitedLog(10L, TimeUnit.SECONDS);

    private static final boolean USE_REGISTERED = LightConeConfig.get().crashProtection.misplacedEntities();

    private SplitFallback() {}

    /** 依區塊座標找歸屬；找不到就用任一個新區域。同一次分割內，結果固定。 */
    public static <T> T forChunk(final Long2ReferenceOpenHashMap<T> regionToData, final int chunkToRegionShift,
                                 final int chunkX, final int chunkZ, final String what) {
        final T found = lookup(regionToData, chunkToRegionShift, chunkX, chunkZ);
        return found != null ? found : any(regionToData, what, chunkX, chunkZ, null);
    }

    /** 直接用 section 座標找歸屬。 */
    public static <T> T forSection(final Long2ReferenceOpenHashMap<T> regionToData, final long sectionKey, final String what) {
        final T found = regionToData.get(sectionKey);
        return found != null ? found : any(regionToData, what + "（section 座標）", CoordinateUtils.getChunkX(sectionKey), CoordinateUtils.getChunkZ(sectionKey), null);
    }

    /**
     * 依實體登記的區塊找歸屬，其次是目前的座標，最後是任一個新區域。
     * 兩者平常相同；不同時，實體的資料在登記的區塊內，只有那個區域可以安全地修正座標。
     * 玩家、連線與實體清單都用這個方法，才會落在同一個區域。
     */
    public static <T> T forEntity(final Long2ReferenceOpenHashMap<T> regionToData, final int chunkToRegionShift,
                                  final Entity entity, final String what) {
        final int chunkX = entity.chunkPosition().x();
        final int chunkZ = entity.chunkPosition().z();
        final T found = lookup(regionToData, chunkToRegionShift, chunkX, chunkZ);
        final T registered = registered(regionToData, chunkToRegionShift, entity);
        if (registered != null && registered != found) {
            return report(registered, what + "，改用登記的區塊", chunkX, chunkZ, entity);
        }
        return found != null ? found : any(regionToData, what, chunkX, chunkZ, entity);
    }

    /** 和 {@link #forEntity} 的結果相同，但不寫紀錄。 */
    static <T> T owner(final Long2ReferenceOpenHashMap<T> regionToData, final int chunkToRegionShift, final Entity entity) {
        final T registered = registered(regionToData, chunkToRegionShift, entity);
        if (registered != null) {
            return registered;
        }
        final T found = lookup(regionToData, chunkToRegionShift, entity.chunkPosition().x(), entity.chunkPosition().z());
        return found != null ? found : regionToData.values().iterator().next();
    }

    /** 座標是否落在實體被分到的區域。 */
    public static <T> boolean isOwned(final Long2ReferenceOpenHashMap<T> regionToData, final int chunkToRegionShift, final Entity entity) {
        if (!USE_REGISTERED) {
            return true;
        }
        final T found = lookup(regionToData, chunkToRegionShift, entity.chunkPosition().x(), entity.chunkPosition().z());
        final T registered = registered(regionToData, chunkToRegionShift, entity);
        return found != null && (registered == null || registered == found);
    }

    private static <T> T registered(final Long2ReferenceOpenHashMap<T> regionToData, final int shift, final Entity entity) {
        return !USE_REGISTERED ? null : lookup(regionToData, shift, entity.moonrise$getSectionX(), entity.moonrise$getSectionZ());
    }

    private static <T> T lookup(final Long2ReferenceOpenHashMap<T> regionToData, final int shift, final int chunkX, final int chunkZ) {
        return regionToData.get(CoordinateUtils.getChunkKey(chunkX >> shift, chunkZ >> shift));
    }

    private static <T> T any(final Long2ReferenceOpenHashMap<T> regionToData, final String what, final int x, final int z, final Entity entity) {
        return report(regionToData.values().iterator().next(), what, x, z, entity);
    }

    private static <T> T report(final T result, final String what, final int x, final int z, final Entity entity) {
        RegionCounters.SPLIT_FALLBACKS.increment();
        final long skipped = LOGS.acquire(what);
        if (skipped >= 0L) {
            LOGGER.error("區域分割時找不到{}的歸屬，已移到其他區域。座標 {},{}{}（同類訊息先前略過 {} 次）",
                what, x, z, entity == null ? "" : "，實體 " + describe(entity), skipped);
        }
        return result;
    }

    // 不可以用 Entity#toString：它會讀取世界狀態，而這時原區域已經失效
    static String describe(final Entity entity) {
        final StringBuilder ret = new StringBuilder(160)
            .append(entity.getClass().getSimpleName()).append('/').append(entity.getUUID())
            .append("，位置 ").append(entity.getX()).append(',').append(entity.getY()).append(',').append(entity.getZ())
            .append("，登記區塊 ").append(entity.moonrise$getSectionX()).append(',').append(entity.moonrise$getSectionZ())
            .append("，已移除 ").append(entity.isRemoved()).append("（").append(entity.getRemovalReason()).append('）');
        if (entity instanceof ServerPlayer player && player.connection != null) {
            ret.append("，連線中 ").append(player.connection.connection.isConnected())
                .append("，斷線位置 ").append(player.connection.disconnectPos);
        }
        return ret.toString();
    }
}
