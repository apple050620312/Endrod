package lightcone.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import lightcone.config.LightConeConfig;
import lightcone.plugin.PluginTiers;
import lightcone.plugin.RegionAccess;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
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
    /** {@link EntityLookup} 每個 {@code ChunkSlicesRegion} 的邊長是 2 的幾次方個區塊。 */
    private static final int AREA_SHIFT = 5;
    private static final int AREA_MASK = (1 << AREA_SHIFT) - 1;
    /** 停住其他區域時，範圍內的區域一直在變就放棄。 */
    private static final int MAX_ROUNDS = 16;

    /** 會擋住其他實體的，例如船與界伏蚌。 */
    public static final EntityTypeTest<Entity, Entity> HARD_COLLIDING = new EntityTypeTest<>() {
        @Override
        public Entity tryCast(final Entity entity) {
            return entity.moonrise$isHardColliding() ? entity : null;
        }

        @Override
        public Class<? extends Entity> getBaseClass() {
            return Entity.class;
        }
    };

    private OwnedQueries() {}

    /**
     * 外掛查詢實體之前呼叫。排隊的外掛會先停住範圍內其他的區域，結果和 Paper 相同。
     *
     * <p>標示支援的外掛只查得到目前區域的實體。別的區域在範圍內沒有已載入的區塊時，結果仍然完整；有的話結果會少，所以只在查詢中心屬於
     * 目前區域時放行，並記錄是哪個外掛。這裡的區域比 Folia 小，同樣的查詢在 Folia 上通常不會跨區，不該因此丟例外。
     *
     * @throws NotOwnedException 查詢的是別的區域，或目前執行緒沒有這個世界的區域
     */
    public static void ensureSearchable(final ServerLevel world, final AABB box, final String reason) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = currentRegion(world);
        if (RegionAccess.mayClaim()) {
            if (isAlone(world, box, region) || holdOthers(world, box)) {
                return;
            }
        } else if (CompactRegions.PRECISE_BORDERS && region != null) {
            if (!reachesOthers(world, box, region)) {
                return;
            }
            if (LightConeConfig.get().plugins.partialSearches()
                && region == world.regioniser.getRegionAtUnsynchronised(chunk((box.minX + box.maxX) * 0.5), chunk((box.minZ + box.maxZ) * 0.5))) {
                final long skipped = LIMIT.acquire("plugin");
                if (skipped >= 0L) {
                    final PluginMeta plugin = PluginTiers.caller();
                    LOGGER.warn("外掛 {} 查詢附近的實體時碰到別的區域，結果不包含那裡的實體：{} {}（同類訊息先前略過 {} 次）",
                        plugin == null ? "（不明）" : plugin.getName(), world.dimension().identifier(), box, skipped);
                }
                return;
            }
        }
        TickThread.ensureTickThread(world, box, reason);
    }

    /** 目前的區域現在可以讀取，而且範圍內沒有別的區域。 */
    private static boolean isAlone(
        final ServerLevel world, final AABB box, final ThreadedRegion<TickRegionData, TickRegionSectionData> region
    ) {
        // 目前的區域可能是借來的，它的執行緒也可能還沒停下。確認時會等，等完再看範圍
        return (region == null || RegionAccess.confirm(region)) && !reachesOthers(world, box, region);
    }

    /** 別的區域在範圍內有沒有已載入的區塊。只看有沒有，不讀取內容。 */
    private static boolean reachesOthers(
        final ServerLevel world, final AABB box, final ThreadedRegion<TickRegionData, TickRegionSectionData> region
    ) {
        return visitLoaded(world, box, (slices, chunkX, chunkZ, owner) -> owner != null && owner != region);
    }

    /**
     * 停住範圍內有已載入區塊的區域。只看已載入的區塊：沒有區域的位置不會有實體，替它們逐一建立參照的話，外掛查幾千格就會有幾萬個，
     * 歸還時要全部合併，會停住整個伺服器很久。
     *
     * @return 範圍內的實體現在都可以讀取。現在不能等待別的區域時回傳 {@code false}
     */
    private static boolean holdOthers(final ServerLevel world, final AABB box) {
        Set<ThreadedRegion<TickRegionData, TickRegionSectionData>> last = Set.of();
        for (int round = 0; round < MAX_ROUNDS; ++round) {
            final Set<ThreadedRegion<TickRegionData, TickRegionSectionData>> held = new ReferenceOpenHashSet<>();
            final int waits = RegionAccess.waits();
            if (visitLoaded(world, box, (slices, chunkX, chunkZ, owner) -> owner != null && held.add(owner) && !RegionAccess.hold(world, chunkX, chunkZ))) {
                return false;
            }
            // 等待期間別人可能前進過，區域會合併或載入新的區塊。整輪都沒有變才算數
            if (waits == RegionAccess.waits() && held.equals(last)) {
                return true;
            }
            last = held;
        }
        return false;
    }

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
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = currentRegion(world);
        if (RegionAccess.mayClaim()) {
            if (isAlone(world, box, region)) {
                return true; // 不必停住任何人，但別的區域隨時可能在範圍內載入新的區塊，所以仍要過濾
            }
            if (holdOthers(world, box)) {
                return false;
            }
        }
        if (region == null || !RegionAccess.confirm(region)) {
            TickThread.ensureTickThread(world, box, "Cannot getEntities asynchronously");
            return false;
        }
        return true;
    }

    /**
     * 同 {@link #mustClip}，用在 Folia 原本沒有檢查、直接讀登記表的入口。外掛會在自己的背景執行緒上這樣查詢，
     * 沒有這個世界的區域時照 Folia 的方式讀取，不丟例外。
     */
    public static boolean mayClip(final ServerLevel world, final AABB box) {
        return (currentRegion(world) != null || RegionAccess.mayClaim()) && mustClip(world, box);
    }

    /**
     * 同 {@link #mustClip}，用在只有外掛會直接呼叫的登記表查詢。標示支援的外掛和在 Folia 上一樣，會得到範圍內所有區域的實體；
     * 排隊的外掛先停住那些區域。
     */
    public static boolean mustClipLookup(final ServerLevel world, final AABB box) {
        return RegionAccess.mayClaim() && mustClip(world, box);
    }

    /** 依序處理範圍內的實體，範圍超出目前區域時只處理自己的部分。核心用這個，不直接查登記表。 */
    public static <T extends Entity> void visit(
        final ServerLevel world, final EntityTypeTest<Entity, T> type, final AABB box, final AbortableIterationConsumer<T> action
    ) {
        if (!mayClip(world, box)) {
            world.moonrise$getEntityLookup().get(type, box, action);
            return;
        }
        final List<T> found = new ArrayList<>();
        getEntities(world, type, null, box, null, found, Integer.MAX_VALUE);
        for (final T entity : found) {
            if (action.accept(entity).shouldAbort()) {
                return;
            }
        }
    }

    /** 只查詢屬於目前區域的區塊。{@code type} 是 null 時不限種類。 */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T extends Entity> void getEntities(
        final ServerLevel world, final EntityTypeTest<Entity, T> type, final Entity except, final AABB box,
        final Predicate<? super T> predicate, final List<? super T> into, final int maxCount
    ) {
        final Class<? extends Entity> base = type == null || type instanceof EntityType ? Entity.class : type.getBaseClass();
        final Predicate filter = type == null || type instanceof EntityType ? predicate : entity -> {
            final T cast = type.tryCast((Entity)entity);
            return cast != null && (predicate == null || predicate.test(cast));
        };
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = currentRegion(world);
        final boolean[] missed = new boolean[1];
        final boolean full = visitLoaded(world, box, (slices, chunkX, chunkZ, owner) -> {
            if (owner != region) {
                missed[0] |= owner != null;
                return false;
            }
            if (type instanceof final EntityType<?> exact) {
                return slices.getEntities(exact, box, (List)into, filter, maxCount);
            }
            if (base == null || base == Entity.class) {
                return slices.getEntities(except, box, (List)into, filter, maxCount);
            }
            return slices.getEntities((Class)base, except, box, (List)into, filter, maxCount);
        });
        if (missed[0] && !full) {
            logMissed("entities", world, box);
        }
    }

    @FunctionalInterface
    private interface Visitor {

        /**
         * @param owner 沒有區域時是 null
         * @return 不用再看其他區塊
         */
        boolean visit(ChunkEntitySlices slices, int chunkX, int chunkZ, ThreadedRegion<TickRegionData, TickRegionSectionData> owner);
    }

    /**
     * 走訪範圍內完整載入的區塊。順序和 {@link EntityLookup} 相同，結果的順序才會和原版一樣。
     *
     * @return {@code visitor} 要求停止
     */
    private static boolean visitLoaded(final ServerLevel world, final AABB box, final Visitor visitor) {
        final EntityLookup lookup = world.moonrise$getEntityLookup();
        final int minX = minChunk(box.minX);
        final int minZ = minChunk(box.minZ);
        final int maxX = maxChunk(box.maxX);
        final int maxZ = maxChunk(box.maxZ);
        for (int areaZ = minZ >> AREA_SHIFT; areaZ <= maxZ >> AREA_SHIFT; ++areaZ) {
            for (int areaX = minX >> AREA_SHIFT; areaX <= maxX >> AREA_SHIFT; ++areaX) {
                final EntityLookup.ChunkSlicesRegion area = lookup.getRegion(areaX, areaZ);
                if (area == null) {
                    continue;
                }
                final int fromX = Math.max(minX, areaX << AREA_SHIFT);
                final int toX = Math.min(maxX, areaX << AREA_SHIFT | AREA_MASK);
                final int toZ = Math.min(maxZ, areaZ << AREA_SHIFT | AREA_MASK);
                for (int chunkZ = Math.max(minZ, areaZ << AREA_SHIFT); chunkZ <= toZ; ++chunkZ) {
                    for (int chunkX = fromX; chunkX <= toX; ++chunkX) {
                        final ChunkEntitySlices slices = area.get(chunkX & AREA_MASK | (chunkZ & AREA_MASK) << AREA_SHIFT);
                        if (slices != null && slices.status.isOrAfter(FullChunkStatus.FULL)
                            && visitor.visit(slices, chunkX, chunkZ, world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ))) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * 上游直接查登記表、之後才略過別的區域的地方使用。略過別的區域是預期的結果，所以不留下記錄。
     *
     * @return 範圍全部屬於目前的區域時回傳 {@code false}，由呼叫者照原本的方式查詢
     */
    public static boolean addOwned(final ServerLevel world, final AABB box, final List<Entity> into) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = currentRegion(world);
        if (region == null || TickThread.isTickThreadFor(world, minChunk(box.minX), minChunk(box.minZ), maxChunk(box.maxX), maxChunk(box.maxZ))) {
            return false;
        }
        visitLoaded(world, box, (slices, chunkX, chunkZ, owner) -> {
            if (owner == region) {
                slices.getEntities((Entity)null, box, into, null);
            }
            return false;
        });
        return true;
    }

    /** 終界龍的部位不在區塊的實體清單裡，查詢實體時要另外確認能不能讀。 */
    public static boolean canSearchPart(final EnderDragonPart part) {
        return TickThread.isTickThreadFor(part)
            || RegionAccess.mayClaim() && part.level() instanceof final ServerLevel world && RegionAccess.hold(world, part.chunkPosition().x(), part.chunkPosition().z());
    }

    /**
     * 讀取區塊附屬的資料之前呼叫。
     *
     * @return 不屬於目前區域，要當成那裡什麼都沒有
     * @throws NotOwnedException 目前執行緒沒有這個世界的區域
     */
    public static boolean mustSkip(final ServerLevel world, final int chunkX, final int chunkZ, final String kind) {
        if (TickThread.isTickThreadFor(world, chunkX, chunkZ) || RegionAccess.reach(world, chunkX, chunkZ)) {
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
