package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelTicks;
import org.bukkit.craftbukkit.entity.CraftMarker;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 外掛依 Paper 的欄位換掉實體與追蹤器時，改到的是實體所在區域的資料。 */
class EntityViewsTest {

    private static final sun.misc.Unsafe UNSAFE = unsafe();

    private final Map<Integer, Entity> byId = new HashMap<>();
    private RegionizedWorldData left;
    private RegionizedWorldData right;
    private ReferenceList<Entity> tracked;
    private IteratorSafeOrderedReferenceSet<Entity> ticking;
    private EntityViews.TrackerMap trackers;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void prepare() throws Exception {
        this.left = data();
        this.right = data();
        final EntityViews.Regions regions = new EntityViews.Regions() {
            @Override
            public RegionizedWorldData of(final Entity entity) {
                return entity.chunkPosition().x() < 10 ? EntityViewsTest.this.left : EntityViewsTest.this.right;
            }

            @Override
            public Entity byId(final int id) {
                return EntityViewsTest.this.byId.get(id);
            }

            @Override
            public Iterable<RegionizedWorldData> all() {
                return List.of(EntityViewsTest.this.left, EntityViewsTest.this.right);
            }
        };
        this.tracked = new EntityViews.TrackedEntities(regions);
        this.ticking = new EntityViews.TickingEntities(regions);
        this.trackers = new EntityViews.TrackerMap(regions);
    }

    @Test
    void 依實體所在的區域增減() throws Exception {
        final Entity near = this.join(1, 1);
        final Entity far = this.join(2, 20);

        assertTrue(this.ticking.contains(far));
        assertTrue(this.tracked.contains(far));
        assertTrue(this.ticking.remove(far));
        assertTrue(this.tracked.remove(far));
        assertFalse(this.ticking.remove(far));
        assertFalse(this.right.hasEntityTickingEntity(far));
        assertFalse(this.right.trackerEntities.contains(far));
        assertTrue(this.left.hasEntityTickingEntity(near));

        assertTrue(this.ticking.add(far));
        assertTrue(this.tracked.add(far));
        assertFalse(this.ticking.add(far));
        assertTrue(this.right.hasEntityTickingEntity(far));
        assertTrue(this.right.trackerEntities.contains(far));
        assertEquals(2, this.tracked.size());
        assertEquals(2, this.ticking.size());
    }

    /** 已經離開世界的實體再加回清單，就沒有人會移除它。 */
    @Test
    void 不在世界裡的實體不會加入() throws Exception {
        final Entity gone = this.entity(3, 1);
        assertFalse(this.ticking.add(gone));
        assertFalse(this.tracked.add(gone));
        assertEquals(0, this.tracked.size());
    }

    @Test
    void 追蹤途中移除時走訪中的陣列不變() throws Exception {
        final Entity first = this.join(1, 1);
        this.join(2, 1);
        final Object[] walking = this.left.trackerEntities.getRawData();
        this.left.iteratingTrackerEntities = true;
        assertTrue(this.tracked.remove(first));
        assertSame(first, walking[0]);
        assertFalse(this.left.trackerEntities.contains(first));
        assertFalse(this.left.iteratingTrackerEntities);
    }

    /** 判斷擁有權與分割區域都看這幾份清單，外掛只知道其中兩份。 */
    @Test
    void 換掉的實體分割後仍在新的區域() throws Exception {
        final Entity old = this.join(1, 20);
        final Entity other = this.join(2, 1);
        this.left = this.right;
        this.right.lightcone$replaceEntity(other, other);
        final Entity now = this.entity(1, 20);
        this.right.lightcone$replaceEntity(old, now);
        assertFalse(this.right.hasEntity(old));
        assertFalse(this.right.hasLoadedEntity(old));
        // 外掛自己也會再換一次
        assertFalse(this.tracked.remove(old));
        assertFalse(this.ticking.remove(old));

        final RegionizedWorldData[] parts = {data(), data()};
        final Long2ReferenceOpenHashMap<RegionizedWorldData> sections = new Long2ReferenceOpenHashMap<>();
        for (int x = 0; x < 30; ++x) {
            sections.put(CoordinateUtils.getChunkKey(x, 0), parts[x < 10 ? 0 : 1]);
        }
        RegionizedWorldData.REGION_CALLBACK.split(this.right, 0, sections, new ReferenceOpenHashSet<>(parts));
        assertTrue(parts[1].hasEntity(now));
        assertTrue(parts[1].hasLoadedEntity(now));
        assertTrue(parts[1].hasEntityTickingEntity(now));
        assertTrue(parts[1].trackerEntities.contains(now));
        assertFalse(parts[1].hasEntityTickingEntity(old));
        assertFalse(parts[0].hasEntity(now));
    }

    @Test
    void 不在這個區域的實體不會被換進來() throws Exception {
        final Entity now = this.entity(1, 1);
        this.left.lightcone$replaceEntity(this.entity(1, 1), now);
        assertFalse(this.left.hasEntity(now));
    }

    /** 外掛用 remove 加 putIfAbsent 換掉追蹤器。 */
    @Test
    void 追蹤器存在實體上() throws Exception {
        final Entity entity = this.join(7, 20);
        final ChunkMap.TrackedEntity before = tracker(entity);
        final ChunkMap.TrackedEntity after = tracker(entity);
        assertNull(this.trackers.get(7));
        assertNull(this.trackers.putIfAbsent(7, before));
        assertSame(before, entity.moonrise$getTrackedEntity());
        assertSame(before, this.trackers.putIfAbsent(7, after));
        assertSame(before, this.trackers.remove(7));
        assertNull(entity.moonrise$getTrackedEntity());
        assertFalse(this.trackers.containsKey(7));
        assertNull(this.trackers.put(7, after));
        assertSame(after, this.trackers.get(7));

        this.join(8, 1);
        assertEquals(1, this.trackers.size());
        assertEquals(List.of(after), new ArrayList<>(this.trackers.values()));
        assertTrue(this.trackers.values().contains(after));
        assertFalse(this.trackers.values().contains(before));
        assertNull(this.trackers.remove(99));
    }

    /** 執行期產生的類別由另一個載入器載入，它的上層才是外掛的載入器。 */
    @Test
    void 產生的類別屬於上層載入器的外掛() throws Exception {
        final PluginMeta meta = new PluginDescriptionFile("Generated", "1", "example.Main");
        final PluginLoader plugin = new PluginLoader(meta);
        final Class<?> generated = new ClassLoader(plugin) {
            Class<?> define() throws Exception {
                try (InputStream in = EntityViewsTest.class.getResourceAsStream("EntityViewsTest$Sample.class")) {
                    final byte[] code = in.readAllBytes();
                    return this.defineClass(Sample.class.getName(), code, 0, code.length);
                }
            }
        }.define();
        assertSame(meta, PluginTiers.ownerOf(generated));
        assertNull(PluginTiers.ownerOf(Sample.class));
        assertNull(PluginTiers.ownerOf(String.class));
    }

    public static final class Sample {}

    private static final class PluginLoader extends ClassLoader implements ConfiguredPluginClassLoader {
        private final PluginMeta meta;

        PluginLoader(final PluginMeta meta) {
            super(EntityViewsTest.class.getClassLoader());
            this.meta = meta;
        }

        @Override
        public PluginMeta getConfiguration() {
            return this.meta;
        }

        @Override
        public Class<?> loadClass(final String name, final boolean resolve, final boolean checkGlobal, final boolean checkLibraries) throws ClassNotFoundException {
            return this.loadClass(name, resolve);
        }

        @Override
        public void init(final JavaPlugin plugin) {}

        @Override
        public JavaPlugin getPlugin() {
            return null;
        }

        @Override
        public PluginClassLoaderGroup getGroup() {
            return null;
        }

        @Override
        public void close() {}
    }

    // ---------------------------------------------------------------- 準備資料

    private static ChunkMap.TrackedEntity tracker(final Entity entity) throws Exception {
        final ChunkMap.TrackedEntity tracker = (ChunkMap.TrackedEntity)UNSAFE.allocateInstance(ChunkMap.TrackedEntity.class);
        set(tracker, "entity", entity);
        return tracker;
    }

    private Entity join(final int id, final int chunkX) throws Exception {
        final Entity entity = this.entity(id, chunkX);
        final RegionizedWorldData data = chunkX < 10 ? this.left : this.right;
        EntityViewsTest.<ReferenceList<Entity>>get(data, "allEntities").add(entity);
        data.addLoadedEntity(entity);
        EntityViewsTest.<IteratorSafeOrderedReferenceSet<Entity>>get(data, "entityTickList").add(entity);
        data.trackerEntities.add(entity);
        this.byId.put(id, entity);
        return entity;
    }

    private Entity entity(final int id, final int chunkX) throws Exception {
        final Marker entity = (Marker)UNSAFE.allocateInstance(Marker.class);
        final CraftMarker bukkit = (CraftMarker)UNSAFE.allocateInstance(CraftMarker.class);
        set(bukkit, "taskScheduler", new EntityScheduler(bukkit));
        set(entity, "id", id);
        set(entity, "bukkitEntity", bukkit);
        set(entity, "chunkPosition", new ChunkPos(chunkX, 0));
        entity.moonrise$setSectionX(chunkX);
        entity.moonrise$setSectionZ(0);
        return entity;
    }

    /** 不經過建構子，因為建構需要一個真正的世界；只補上會用到的集合。 */
    private static RegionizedWorldData data() throws Exception {
        final RegionizedWorldData data = (RegionizedWorldData)UNSAFE.allocateInstance(RegionizedWorldData.class);
        for (final Field field : RegionizedWorldData.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            final Class<?> type = field.getType();
            Object value = null;
            if (type == ReferenceList.class) {
                value = new ReferenceList<>(new Entity[0]);
            } else if (type == List.class) {
                value = new ArrayList<>();
            } else if (type == LevelTicks.class) {
                value = new LevelTicks<>(key -> true, lightcone.config.TestWorlds.world(), true);
            } else if (type == lightcone.world.SpawnTimers.class) {
                value = new lightcone.world.SpawnTimers();
            } else if (type == Set.class) {
                value = new ReferenceOpenHashSet<>();
            } else if (type == IteratorSafeOrderedReferenceSet.class || type == CopyOnWriteArrayList.class
                || type == EntityScheduler.EntitySchedulerTickList.class
                || Collection.class.isAssignableFrom(type) && !type.isInterface() && type != ArrayDeque.class) {
                value = type.getConstructor().newInstance();
            }
            if (value != null) {
                field.setAccessible(true);
                field.set(data, value);
            }
        }
        return data;
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(final Object object, final String name) throws Exception {
        return (T)field(object.getClass(), name).get(object);
    }

    private static void set(final Object object, final String name, final Object value) throws Exception {
        final Field field = field(object.getClass(), name);
        field.set(object, value);
    }

    private static Field field(final Class<?> type, final String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (final Field field : current.getDeclaredFields()) {
                if (field.getName().equals(name)) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static sun.misc.Unsafe unsafe() {
        try {
            final Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe)field.get(null);
        } catch (final ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }
}
