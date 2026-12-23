package io.github.apple050620312.lightcone.benchmark.metrics.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.apple050620312.lightcone.benchmark.metrics.RegionKeys;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSourceException;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.craftbukkit.CraftWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RegionSourcesTest {

    /** 由另一個類別載入器執行的進入點。直接反射 {@link RegionSources} 會連帶載入這裡沒有的 Bukkit 類別。 */
    public static final class WithoutWorlds {

        private WithoutWorlds() {
        }

        public static void create() {
            RegionSources.threaded("papermc:folia", List.of());
        }
    }

    private final List<CraftWorld> worlds = List.of(new CraftWorld(), new CraftWorld());

    private static ThreadedRegionizer.ThreadedRegion region(final CraftWorld world, final long id) {
        final ThreadedRegionizer regionizer = world.getHandle().regioniser;
        final ThreadedRegionizer.ThreadedRegion region = new ThreadedRegionizer.ThreadedRegion(id, regionizer,
            new TickRegions.TickRegionData(id * 10L, new TickRegions.RegionStats(1, 2, 3)));
        regionizer.regions.add(region);
        return region;
    }

    @AfterEach
    void leaveRegion() {
        TickRegionScheduler.setCurrentRegion(null);
    }

    @Test
    void readsRegionsOfEveryWorld() {
        final RegionSource source = RegionSources.threaded("canvasmc:canvas", this.worlds);
        assertEquals("canvas", source.kind());
        region(this.worlds.get(0), 4L);
        final ThreadedRegionizer.ThreadedRegion second = region(this.worlds.get(1), 4L);

        final List<String> seen = new ArrayList<>();
        source.snapshot((key, serverTick, players, entities, chunks) ->
            seen.add(RegionKeys.format(key) + "/" + serverTick + "/" + players + "/" + entities + "/" + chunks));
        assertEquals(List.of("w0:4/40/1/2/3", "w1:4/40/1/2/3"), seen);

        assertEquals(RegionKeys.NONE, source.currentRegionKey());
        TickRegionScheduler.setCurrentRegion(second);
        assertEquals(RegionKeys.of(1, 4L), source.currentRegionKey());
        TickRegionScheduler.setCurrentRegion(region(new CraftWorld(), 9L)); // 啟動後才建立的世界
        assertEquals(RegionKeys.NONE, source.currentRegionKey());
    }

    @Test
    void unknownServerIsRejected() {
        assertThrows(RegionSourceException.class, () -> RegionSources.threaded("example:fork", this.worlds));
    }

    /** 內部類別改名或被移除時，必須在啟動時回報，不能等到量測才發現。 */
    @ParameterizedTest
    @ValueSource(strings = {
        "io.papermc.paper.threadedregions.TickRegions$RegionStats",
        "io.papermc.paper.threadedregions.TickRegionScheduler",
        "net.minecraft.server.level.ServerLevel",
    })
    void missingInternalClassIsReported(final String missing) throws Exception {
        final List<URL> classpath = new ArrayList<>();
        for (final String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            classpath.add(Path.of(entry).toUri().toURL());
        }
        try (URLClassLoader loader = new URLClassLoader(classpath.toArray(URL[]::new),
            ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                if (name.equals(missing)) {
                    throw new ClassNotFoundException(name);
                }
                return super.findClass(name);
            }
        }) {
            final Method create = loader.loadClass(WithoutWorlds.class.getName()).getMethod("create");
            final Throwable error = assertThrows(InvocationTargetException.class, () -> create.invoke(null)).getCause();
            assertEquals(RegionSourceException.class.getName(), error.getClass().getName(), error.toString());
            assertTrue(error.getMessage().contains(missing.replace('.', '/'))
                || error.getMessage().contains(missing), error.getMessage());
        }
    }
}
