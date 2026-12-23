package lightcone.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import lightcone.plugin.RegionAccess;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;

/**
 * 範圍超出目前區域的查詢，只處理屬於目前區域的部分。
 *
 * <p>範圍外沒有區域的位置不會有已載入的實體，略過的結果和原版相同。範圍外是別的區域時結果會少，所以要留下記錄。
 */
public final class OwnedQueries {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(60L, TimeUnit.SECONDS);
    /** 實體登記在座標所在的區塊，但碰撞箱會伸到旁邊，查詢時要多看的距離。和 {@link EntityLookup} 相同。 */
    private static final int ENTITY_REACH = 2;

    private OwnedQueries() {}

    /**
     * 查詢實體之前呼叫。
     *
     * @return 必須改用 {@link #getEntities} 只查自己的部分
     * @throws NotOwnedException 目前執行緒沒有這個世界的區域
     */
    public static boolean mustClip(final ServerLevel world, final AABB box) {
        if (TickThread.isTickThreadFor(world, minChunk(box.minX), minChunk(box.minZ), maxChunk(box.maxX), maxChunk(box.maxZ))) {
            return false;
        }
        final boolean owned = TickThread.isTickThreadFor(world, box);
        if (!owned && RegionAccess.claim(world, chunk(box.minX), chunk(box.minZ), chunk(box.maxX), chunk(box.maxZ))) {
            return false;
        }
        if (currentRegion(world) == null) {
            if (!owned) {
                TickThread.ensureTickThread(world, box, "Cannot getEntities asynchronously");
            }
            return false;
        }
        return true;
    }

    /** 只查詢屬於目前區域的區塊。{@code type} 是 null 時不限種類。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends Entity> void getEntities(
        final ServerLevel world, final EntityTypeTest<Entity, T> type, final Entity except, final AABB box,
        final Predicate<? super T> predicate, final List<? super T> into, final int maxCount
    ) {
        final EntityLookup lookup = world.moonrise$getEntityLookup();
        final Class<? extends Entity> base = type == null || type instanceof EntityType ? Entity.class : type.getBaseClass();
        final Predicate filter = type == null || type instanceof EntityType ? predicate : entity -> {
            final T cast = type.tryCast((Entity)entity);
            return cast != null && (predicate == null || predicate.test(cast));
        };
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = currentRegion(world);
        final int shift = world.regioniser.sectionChunkShift;
        final int minX = minChunk(box.minX);
        final int minZ = minChunk(box.minZ);
        final int maxX = maxChunk(box.maxX);
        final int maxZ = maxChunk(box.maxZ);
        boolean missed = false;
        for (int sectionZ = minZ >> shift; sectionZ <= maxZ >> shift; ++sectionZ) {
            for (int sectionX = minX >> shift; sectionX <= maxX >> shift; ++sectionX) {
                final ThreadedRegion<TickRegionData, TickRegionSectionData> at = world.regioniser.getRegionAtUnsynchronised(sectionX << shift, sectionZ << shift);
                if (at != region) {
                    missed |= at != null;
                    continue;
                }
                for (int chunkZ = Math.max(minZ, sectionZ << shift), toZ = Math.min(maxZ, (sectionZ << shift) + (1 << shift) - 1); chunkZ <= toZ; ++chunkZ) {
                    for (int chunkX = Math.max(minX, sectionX << shift), toX = Math.min(maxX, (sectionX << shift) + (1 << shift) - 1); chunkX <= toX; ++chunkX) {
                        final ChunkEntitySlices slices = lookup.getChunk(chunkX, chunkZ);
                        if (slices == null || !slices.status.isOrAfter(FullChunkStatus.FULL)) {
                            continue;
                        }
                        final boolean full;
                        if (type instanceof final EntityType<?> exact) {
                            full = slices.getEntities(exact, box, (List)into, filter, maxCount);
                        } else if (base == null || base == Entity.class) {
                            full = slices.getEntities(except, box, (List)into, filter, maxCount);
                        } else {
                            full = slices.getEntities((Class)base, except, box, (List)into, filter, maxCount);
                        }
                        if (full) {
                            return;
                        }
                    }
                }
            }
        }
        if (missed) {
            logMissed("entities", world, box);
        }
    }

    /**
     * 讀取區塊附屬的資料之前呼叫。
     *
     * @return 不屬於目前區域，要當成那裡什麼都沒有
     * @throws NotOwnedException 目前執行緒沒有這個世界的區域
     */
    public static boolean mustSkip(final ServerLevel world, final int chunkX, final int chunkZ, final String kind) {
        if (TickThread.isTickThreadFor(world, chunkX, chunkZ) || RegionAccess.claim(world, chunkX, chunkZ)) {
            return false;
        }
        if (currentRegion(world) == null) {
            TickThread.ensureTickThread(world, chunkX, chunkZ, "Cannot search off-main");
            return false;
        }
        if (world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ) != null) {
            logMissed(kind, world, chunkX + "," + chunkZ);
        }
        return true;
    }

    private static ThreadedRegion<TickRegionData, TickRegionSectionData> currentRegion(final ServerLevel world) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        return region != null && region.regioniser.world == world ? region : null;
    }

    private static void logMissed(final String kind, final ServerLevel world, final Object where) {
        final long skipped = LIMIT.acquire(kind);
        if (skipped >= 0L) {
            LOGGER.warn("查詢範圍（{}）包含別的區域，只處理了自己的部分：{} {}（同類訊息先前略過 {} 次）", kind, world.dimension().identifier(), where, skipped);
        }
    }

    private static int chunk(final double block) {
        return CoordinateUtils.getChunkCoordinate(block);
    }

    private static int minChunk(final double block) {
        return Mth.floor(block) - ENTITY_REACH >> 4;
    }

    private static int maxChunk(final double block) {
        return Mth.floor(block) + ENTITY_REACH >> 4;
    }
}
