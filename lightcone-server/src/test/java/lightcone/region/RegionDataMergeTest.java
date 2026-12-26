package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.ticks.LevelTicks;
import org.bukkit.craftbukkit.entity.CraftMarker;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 直接呼叫伺服器使用的合併與分割程式：分合之後，執行順序和一直在同一區時相同。 */
class RegionDataMergeTest {

    private static final sun.misc.Unsafe UNSAFE = unsafe();
    /** 一個 section 一個區塊，區塊 0～9 屬於左邊，其餘屬於右邊。 */
    private static final int SHIFT = 0;
    /** 查詢位置時會丟出例外的方塊實體。 */
    private static final int BROKEN = Integer.MIN_VALUE;

    private final Map<Object, String> names = new IdentityHashMap<>();
    private int lastId;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 分割後實體照原本的執行順序() throws Exception {
        final RegionizedWorldData from = data();
        final Entity extra = entity("extra", 1);
        final Entity first = entity("first", 1);
        final Entity second = entity("second", 1);
        final Entity far = entity("far", 20);
        for (final Entity entity : List.of(extra, first, far, second)) {
            track(from, entity);
        }
        untrack(from, extra);

        final RegionizedWorldData[] parts = split(from);
        assertEquals(List.of("first", "second"), entities(parts[0]));
        assertEquals(List.of("far"), entities(parts[1]));
    }

    @Test
    void 合併後實體照加入世界的先後執行() throws Exception {
        final RegionizedWorldData left = data();
        final RegionizedWorldData right = data();
        track(left, entity("1", 1));
        track(right, entity("2", 20));
        track(left, entity("3", 1));
        track(right, entity("4", 20));
        merge(left, right);
        assertEquals(List.of("1", "2", "3", "4"), entities(right));
    }

    @Test
    void 合併後方塊實體照加入世界的先後執行() throws Exception {
        final RegionizedWorldData left = data();
        final RegionizedWorldData right = data();
        addTicker(left, "1", 1);
        addTicker(right, "2", 20);
        addTicker(left, "3", 1);
        addTicker(right, "4", 20);
        merge(left, right);
        assertEquals(List.of("1", "2", "3", "4"), tickers(right));
    }

    /** 執行途中加入的方塊實體，下一個 tick 才排進清單，會排在兩個 tick 之間加入的後面。 */
    @Test
    void 延後加入的方塊實體維持實際排入的順序() throws Exception {
        final RegionizedWorldData left = data();
        final RegionizedWorldData right = data();
        left.setTickingBlockEntities(true);
        addTicker(left, "延後", 1);
        left.setTickingBlockEntities(false);
        addTicker(left, "直接", 1);
        addTicker(right, "右", 20);
        left.pushPendingTickingBlockEntities();
        merge(right, left);
        assertEquals(List.of("直接", "右", "延後"), tickers(left));
    }

    /** 反覆加入、移除、分割、合併，和一直只有一份清單時比對。 */
    @Test
    void 反覆分合後和沒有分合時相同() throws Exception {
        for (int seed = 0; seed < 200; ++seed) {
            final Random random = new Random(seed);
            final List<String> expectedEntities = new ArrayList<>();
            final List<String> expectedTickers = new ArrayList<>();
            final Map<String, Entity> alive = new HashMap<>();
            RegionizedWorldData[] parts = {data(), data()};
            RegionizedWorldData whole = null;
            for (int step = 0; step < 120; ++step) {
                final int side = random.nextInt(2);
                final RegionizedWorldData target = whole != null ? whole : parts[side];
                final int action = random.nextInt(10);
                final String name = side + ":" + step;
                if (action < 4) {
                    final Entity entity = entity(name, side == 0 ? 1 : 20);
                    track(target, entity);
                    alive.put(name, entity);
                    expectedEntities.add(name);
                } else if (action < 7) {
                    addTicker(target, name, side == 0 ? 1 : 20);
                    expectedTickers.add(name);
                } else if (action < 9) {
                    if (!expectedEntities.isEmpty()) {
                        final String gone = expectedEntities.remove(random.nextInt(expectedEntities.size()));
                        untrack(whole != null ? whole : parts[gone.charAt(0) - '0'], alive.remove(gone));
                    }
                } else if (whole == null) {
                    final int into = random.nextInt(2);
                    merge(parts[1 - into], parts[into]);
                    whole = parts[into];
                } else {
                    parts = split(whole);
                    whole = null;
                }
            }
            if (whole == null) {
                merge(parts[0], parts[1]);
                whole = parts[1];
            }
            assertEquals(expectedEntities, entities(whole), "實體，亂數種子 " + seed);
            assertEquals(expectedTickers, tickers(whole), "方塊實體，亂數種子 " + seed);
        }
    }

    /** 過期的紀錄只從最前面移除，所以合併後必須依時間排列，否則火把會提早燒毀。 */
    @Test
    void 合併後火把的切換紀錄依時間排列() throws Exception {
        final RegionizedWorldData left = data();
        final RegionizedWorldData right = data();
        left.setRedstoneGameTime(100L);
        right.setRedstoneGameTime(1000L);
        left.redstoneUpdateInfos = new ArrayDeque<>(List.of(toggle(1, 50L), toggle(1, 90L)));
        right.redstoneUpdateInfos = new ArrayDeque<>(List.of(toggle(20, 970L), toggle(20, 995L)));
        merge(left, right);
        final Field when = RedstoneTorchBlock.Toggle.class.getDeclaredField("when");
        when.setAccessible(true);
        final List<Long> times = new ArrayList<>();
        for (final RedstoneTorchBlock.Toggle toggle : right.redstoneUpdateInfos) {
            times.add(when.getLong(toggle));
        }
        assertEquals(List.of(950L, 970L, 990L, 995L), times);
    }

    /** 反覆合併到時間不同的區域，每個區塊自己的時間仍然每個 tick 只前進 1。 */
    @Test
    void 合併後區塊的週期相位不變() throws Exception {
        final Field offset = LevelChunk.class.getField("lightcone$timeOffset");
        final RegionizedWorldData left = data();
        final RegionizedWorldData right = data();
        final LevelChunk near = chunk(1);
        final LevelChunk far = chunk(20);
        RegionDataMergeTest.<ReferenceList<LevelChunk>>get(left, "chunks").add(near);
        RegionDataMergeTest.<ReferenceList<LevelChunk>>get(right, "chunks").add(far);
        left.setRedstoneGameTime(103L);
        right.setRedstoneGameTime(1000L);

        merge(left, right);
        assertEquals(103L, right.getRedstoneGameTime() + offset.getLong(near));
        assertEquals(1000L, right.getRedstoneGameTime() + offset.getLong(far));

        right.setRedstoneGameTime(1010L);
        final RegionizedWorldData[] parts = split(right);
        parts[0].setRedstoneGameTime(parts[0].getRedstoneGameTime() + 3L); // 左邊跑得比較快
        parts[1].setRedstoneGameTime(parts[1].getRedstoneGameTime() + 1L);
        merge(parts[1], parts[0]);
        assertEquals(116L, parts[0].getRedstoneGameTime() + offset.getLong(near));
        assertEquals(1011L, parts[0].getRedstoneGameTime() + offset.getLong(far));
    }

    /** 一筆資料搬不過去時，只有它留下錯誤。同一區的連線、玩家與其他實體都沒有搬的話，整個區域會停住不動。 */
    @Test
    void 分割與合併時一筆資料出錯不影響其他的() throws Exception {
        final RegionizedWorldData all = data();
        track(all, entity("1", 1));
        track(all, broken("壞掉的實體", 2));
        track(all, entity("2", 3));
        addTicker(all, "3", 1);
        addTicker(all, "壞掉的方塊實體", BROKEN);
        addTicker(all, "4", 20);
        final RegionizedWorldData[] parts = split(all);
        assertEquals(List.of("1", "2"), entities(parts[0]).stream().filter(name -> !name.startsWith("壞")).toList());
        assertEquals(List.of("3"), tickers(parts[0]));
        assertEquals(List.of("4"), tickers(parts[1]));

        track(parts[0], broken("壞掉的實體", 4));
        track(parts[0], entity("5", 5));
        merge(parts[0], parts[1]);
        assertEquals(List.of("1", "2", "5"), entities(parts[1]).stream().filter(name -> !name.startsWith("壞")).toList());
        assertEquals(List.of("3", "4"), tickers(parts[1]));
    }

    /** 沒有登記排程的話，外掛排給它的工作會留在已經結束的區域，再也不執行。 */
    @Test
    void 合併時調整時間失敗的實體仍登記到新的區域() throws Exception {
        final RegionizedWorldData from = data();
        final RegionizedWorldData into = data();
        final Entity entity = entity(BrokenClock.class, "調整時間會出錯", 1);
        track(from, entity);
        track(from, entity("1", 2));
        merge(from, into);
        assertEquals(List.of("調整時間會出錯", "1"), entities(into));
        assertSame(RegionDataMergeTest.<Object>get(into, "entitySchedulerTickList"),
            RegionDataMergeTest.<Object>get(entity.getBukkitEntity().taskScheduler, "scheduledList"));
    }

    @Test
    void 關閉時和Folia相同_出錯就丟出例外(@org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path file = dir.resolve("lightcone.yml");
        java.nio.file.Files.writeString(file, "crash-protection:\n  finish-region-changes: false\n");
        lightcone.config.LightConeConfig.load(file);
        try {
            final RegionizedWorldData all = data();
            track(all, broken("壞掉的實體", 2));
            org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class, () -> split(all));
            org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class, () -> merge(all, data()));
        } finally {
            lightcone.config.LightConeConfig.load(dir.resolve("defaults.yml"));
        }
    }

    // ---------------------------------------------------------------- 準備資料

    /** 合併時調整時間會丟出例外。 */
    private static final class BrokenClock extends Marker {

        private BrokenClock() {
            super(null, null);
        }

        @Override
        public void updateTicks(final long fromTickOffset, final long fromRedstoneTimeOffset) {
            throw new IllegalStateException("測試");
        }
    }

    /** 查詢 Bukkit 實體時會丟出 NullPointerException。 */
    private Entity broken(final String name, final int chunkX) throws Exception {
        final Entity entity = entity(name, chunkX);
        set(entity, "bukkitEntity", null);
        return entity;
    }

    private static void merge(final RegionizedWorldData from, final RegionizedWorldData into) {
        RegionizedWorldData.REGION_CALLBACK.merge(from, into, 0L);
    }

    private static RegionizedWorldData[] split(final RegionizedWorldData from) throws Exception {
        final RegionizedWorldData[] parts = {data(), data()};
        final Long2ReferenceOpenHashMap<RegionizedWorldData> sections = new Long2ReferenceOpenHashMap<>();
        for (int x = 0; x < 30; ++x) {
            sections.put(CoordinateUtils.getChunkKey(x, 0), parts[x < 10 ? 0 : 1]);
        }
        RegionizedWorldData.REGION_CALLBACK.split(from, SHIFT, sections, new ReferenceOpenHashSet<>(parts));
        return parts;
    }

    private Entity entity(final String name, final int chunkX) throws Exception {
        return entity(Marker.class, name, chunkX);
    }

    private Entity entity(final Class<? extends Marker> type, final String name, final int chunkX) throws Exception {
        final Marker entity = (Marker)UNSAFE.allocateInstance(type);
        final CraftMarker bukkit = (CraftMarker)UNSAFE.allocateInstance(CraftMarker.class);
        set(bukkit, "taskScheduler", new EntityScheduler(bukkit));
        set(entity, "id", ++this.lastId);
        set(entity, "bukkitEntity", bukkit);
        set(entity, "chunkPosition", new ChunkPos(chunkX, 0));
        entity.moonrise$setSectionX(chunkX);
        entity.moonrise$setSectionZ(0);
        this.names.put(entity, name);
        return entity;
    }

    /** 和 {@code addEntity}、{@code addEntityTickingEntity} 相同，只略過需要執行中區域的擁有權檢查。 */
    private static void track(final RegionizedWorldData data, final Entity entity) throws Exception {
        RegionDataMergeTest.<ReferenceList<Entity>>get(data, "allEntities").add(entity);
        RegionDataMergeTest.<IteratorSafeOrderedReferenceSet<Entity>>get(data, "entityTickList").add(entity);
        TickOrder.stamp(entity);
    }

    private static void untrack(final RegionizedWorldData data, final Entity entity) throws Exception {
        RegionDataMergeTest.<ReferenceList<Entity>>get(data, "allEntities").remove(entity);
        RegionDataMergeTest.<IteratorSafeOrderedReferenceSet<Entity>>get(data, "entityTickList").remove(entity);
    }

    private void addTicker(final RegionizedWorldData data, final String name, final int chunkX) throws Exception {
        final Class<?> type = Class.forName("net.minecraft.world.level.chunk.LevelChunk$RebindableTickingBlockEntityWrapper");
        final var constructor = type.getDeclaredConstructor(TickingBlockEntity.class);
        constructor.setAccessible(true);
        final TickingBlockEntity ticker = (TickingBlockEntity)constructor.newInstance(
            new FakeTicker(chunkX == BROKEN ? null : new BlockPos(chunkX << 4, 0, 0)));
        final boolean ticking = RegionDataMergeTest.<Boolean>get(data, "tickingBlockEntities");
        RegionDataMergeTest.<List<TickingBlockEntity>>get(data, ticking ? "pendingBlockEntityTickers" : "blockEntityTickers").add(ticker);
        TickOrder.stamp(ticker);
        this.names.put(ticker, name);
    }

    private List<String> entities(final RegionizedWorldData data) throws Exception {
        final List<String> ret = new ArrayList<>();
        final Iterator<Entity> iterator = RegionDataMergeTest.<IteratorSafeOrderedReferenceSet<Entity>>get(data, "entityTickList").unsafeIterator();
        while (iterator.hasNext()) {
            ret.add(this.names.get(iterator.next()));
        }
        return ret;
    }

    private List<String> tickers(final RegionizedWorldData data) {
        return data.getBlockEntityTickers().stream().map(this.names::get).toList();
    }

    private static RedstoneTorchBlock.Toggle toggle(final int chunkX, final long when) {
        return new RedstoneTorchBlock.Toggle(new BlockPos(chunkX << 4, 0, 0), when);
    }

    private static LevelChunk chunk(final int x) throws Exception {
        final LevelChunk chunk = (LevelChunk)UNSAFE.allocateInstance(LevelChunk.class);
        set(chunk, "chunkPos", new ChunkPos(x, 0));
        return chunk;
    }

    /** 不經過建構子，因為建構需要一個真正的世界；只補上合併與分割會用到的集合。 */
    private static RegionizedWorldData data() throws Exception {
        final RegionizedWorldData data = (RegionizedWorldData)UNSAFE.allocateInstance(RegionizedWorldData.class);
        for (final Field field : RegionizedWorldData.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            final Class<?> type = field.getType();
            Object value = null;
            if (type == ReferenceList.class) {
                value = new ReferenceList<>(new Object[0]);
            } else if (type == List.class) {
                value = new ArrayList<>();
            } else if (type == LevelTicks.class) {
                value = new LevelTicks<>(key -> true, lightcone.config.TestWorlds.world(), true);
            } else if (type == net.minecraft.server.level.ServerLevel.class) {
                value = lightcone.config.TestWorlds.world();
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

    private record FakeTicker(BlockPos pos) implements TickingBlockEntity {
        @Override
        public void tick() {}

        @Override
        public boolean isRemoved() {
            return false;
        }

        @Override
        public BlockPos getPos() {
            return this.pos;
        }

        @Override
        public String getType() {
            return "test";
        }

        @Override
        public BlockEntity getTileEntity() {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T get(final Object object, final String name) throws Exception {
        return (T)field(object.getClass(), name).get(object);
    }

    private static void set(final Object object, final String name, final Object value) throws Exception {
        field(object.getClass(), name).set(object, value);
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
