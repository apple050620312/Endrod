package io.github.apple050620312.lightcone.benchmark.metrics.server;

import static java.lang.invoke.MethodType.methodType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;

/**
 * 分區伺服器內部類別的存取點，全部是 public 成員。
 *
 * <p>欄位必須是 {@code static final}，JIT 才能把呼叫行內展開。只有分區伺服器會初始化這個類別；
 * 找不到任何一個成員時初始化失敗，由 {@link RegionSources} 回報。</p>
 */
final class FoliaHandles {

    private static final String PACKAGE = "io.papermc.paper.threadedregions.";

    /** {@code () -> ThreadedRegion}，不在 region 內時為 null。 */
    static final MethodHandle CURRENT_REGION;
    /** {@code (ThreadedRegion) -> long} */
    static final MethodHandle REGION_ID;
    /** {@code (ThreadedRegion) -> ThreadedRegionizer} */
    static final MethodHandle REGION_REGIONIZER;
    /** {@code (ThreadedRegion) -> TickRegionData} */
    static final MethodHandle REGION_DATA;
    /** {@code (TickRegionData) -> long} */
    static final MethodHandle CURRENT_TICK;
    /** {@code (TickRegionData) -> RegionStats} */
    static final MethodHandle REGION_STATS;
    static final MethodHandle PLAYER_COUNT;
    static final MethodHandle ENTITY_COUNT;
    static final MethodHandle CHUNK_COUNT;
    /** {@code (ThreadedRegionizer, Consumer) -> void}，不上鎖。 */
    static final MethodHandle FOR_EACH_REGION;
    /** {@code (CraftWorld) -> ServerLevel} */
    static final MethodHandle WORLD_HANDLE;
    /** {@code (ServerLevel) -> ThreadedRegionizer} */
    static final MethodHandle WORLD_REGIONIZER;

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            final Class<?> regionizer = find(PACKAGE + "ThreadedRegionizer");
            final Class<?> region = find(PACKAGE + "ThreadedRegionizer$ThreadedRegion");
            final Class<?> regionData = find(PACKAGE + "ThreadedRegionizer$ThreadedRegionData");
            final Class<?> tickData = find(PACKAGE + "TickRegions$TickRegionData");
            final Class<?> stats = find(PACKAGE + "TickRegions$RegionStats");
            final Class<?> level = find("net.minecraft.server.level.ServerLevel");
            final Class<?> world = find("org.bukkit.craftbukkit.CraftWorld");
            final MethodType toObject = methodType(Object.class, Object.class);
            final MethodType toLong = methodType(long.class, Object.class);
            final MethodType toInt = methodType(int.class, Object.class);

            CURRENT_REGION = lookup.findStatic(find(PACKAGE + "TickRegionScheduler"), "getCurrentRegion",
                methodType(region)).asType(methodType(Object.class));
            REGION_ID = lookup.findGetter(region, "id", long.class).asType(toLong);
            REGION_REGIONIZER = lookup.findGetter(region, "regioniser", regionizer).asType(toObject);
            REGION_DATA = lookup.findVirtual(region, "getData", methodType(regionData)).asType(toObject);
            CURRENT_TICK = lookup.findVirtual(tickData, "getCurrentTick", methodType(long.class)).asType(toLong);
            REGION_STATS = lookup.findVirtual(tickData, "getRegionStats", methodType(stats)).asType(toObject);
            PLAYER_COUNT = lookup.findVirtual(stats, "getPlayerCount", methodType(int.class)).asType(toInt);
            ENTITY_COUNT = lookup.findVirtual(stats, "getEntityCount", methodType(int.class)).asType(toInt);
            CHUNK_COUNT = lookup.findVirtual(stats, "getChunkCount", methodType(int.class)).asType(toInt);
            FOR_EACH_REGION = lookup.findVirtual(regionizer, "computeForAllRegionsUnsynchronised",
                methodType(void.class, Consumer.class)).asType(methodType(void.class, Object.class, Consumer.class));
            WORLD_HANDLE = lookup.findVirtual(world, "getHandle", methodType(level)).asType(toObject);
            WORLD_REGIONIZER = lookup.findGetter(level, "regioniser", regionizer).asType(toObject);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private FoliaHandles() {
    }

    /** 只載入、不初始化，檢查時不會觸發伺服器程式碼。 */
    private static Class<?> find(final String name) throws ClassNotFoundException {
        return Class.forName(name, false, FoliaHandles.class.getClassLoader());
    }
}
