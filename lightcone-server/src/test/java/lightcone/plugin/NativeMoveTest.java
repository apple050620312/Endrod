package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import com.google.common.collect.ImmutableList;
import lightcone.config.LightConeConfig;
import lightcone.region.ForeignMoves;
import lightcone.region.NotOwnedException;
import lightcone.tracker.ConnectionBatchTest;
import lightcone.tracker.TrackerPass;
import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.threadedregions.RegionizedData;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.phys.Vec3;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

/** 標示支援的外掛直接把實體的座標改到別的區域：借不到兩邊時，必須在改變任何狀態之前丟出例外。 */
class NativeMoveTest {

    private static final int FAR = 100;
    private static final int GLOBAL = Integer.MIN_VALUE;
    private static final Vec3 HERE = new Vec3(8.0, 64.0, 8.0);
    private static Unsafe unsafe;

    @TempDir
    Path dir;
    private ServerLevel world;
    private ThreadedRegionizer<TickRegionData, TickRegionSectionData> regions;
    private Entity entity;

    /** 由外掛的類別載入器載入，模擬外掛直接改座標。 */
    public static final class Mover implements UnaryOperator<Object> {
        @Override
        public Object apply(final Object entity) {
            if (entity instanceof final Supplier<?> work) {
                return work.get();
            }
            ((Entity)entity).setPosRaw(FAR * 16 + 8.0, 64.0, 8.0, false);
            return null;
        }
    }

    private abstract static class Loader extends ClassLoader implements ConfiguredPluginClassLoader {
        Loader(final ClassLoader parent) {
            super(parent);
        }
    }

    @SuppressWarnings("unchecked")
    private static UnaryOperator<Object> plugin() throws Exception {
        final String name = Mover.class.getName();
        final PluginDescriptionFile meta = new PluginDescriptionFile("Mover", "1", "x.Main");
        final ClassLoader loader = new Loader(NativeMoveTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(final String wanted, final boolean resolve) throws ClassNotFoundException {
                if (!wanted.equals(name)) {
                    return super.loadClass(wanted, resolve);
                }
                try (InputStream in = this.getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    final byte[] code = in.readAllBytes();
                    return this.defineClass(name, code, 0, code.length);
                } catch (final java.io.IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }

            @Override public io.papermc.paper.plugin.configuration.PluginMeta getConfiguration() { return meta; }
            @Override public Class<?> loadClass(final String wanted, final boolean resolve, final boolean global, final boolean libraries) throws ClassNotFoundException { return this.loadClass(wanted, resolve); }
            @Override public void init(final org.bukkit.plugin.java.JavaPlugin plugin) {}
            @Override public org.bukkit.plugin.java.JavaPlugin getPlugin() { return null; }
            @Override public io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup getGroup() { return null; }
            @Override public void close() {}
        };
        return (UnaryOperator<Object>)loader.loadClass(name).getConstructor().newInstance();
    }

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static void put(final Object on, final Class<?> type, final String name, final Object value) throws Exception {
        unsafe.putObject(on, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }

    @BeforeEach
    void start() throws Exception {
        this.configure(true);
        active(true);
        this.world = (ServerLevel)unsafe.allocateInstance(ServerLevel.class);
        this.regions = new ThreadedRegionizer<>(8, 0.0, 1, 1, 1, 1, this.world, new Callbacks());
        put(this.world, ServerLevel.class, "regioniser", this.regions);
        put(this.world, Level.class, "dimension", ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace("test")));
        put(this.world, Level.class, "worldRegionData", new RegionizedData<>(null, region -> this.data(this.isHome(region)), new Keep()));
        this.regions.addChunk(0, 0);
        this.regions.addChunk(FAR, 0);
        this.entity = (Entity)unsafe.allocateInstance(ArmorStand.class);
        put(this.entity, Entity.class, "level", this.world);
        put(this.entity, Entity.class, "type", EntityTypes.ARMOR_STAND);
        put(this.entity, Entity.class, "posLock", new Object());
        put(this.entity, Entity.class, "passengers", ImmutableList.of());
        this.entity.setId(1);
        put(this.entity, Entity.class, "deltaMovement", Vec3.ZERO);
        put(this.entity, Entity.class, "position", HERE);
        put(this.entity, Entity.class, "blockPosition", BlockPos.containing(HERE));
        put(this.entity, Entity.class, "chunkPosition", new ChunkPos(0, 0));
        unsafe.putBoolean(this.entity, unsafe.objectFieldOffset(Entity.class.getDeclaredField("firstTick")), true);
        put(this.entity, Entity.class, "levelCallback", new EntityInLevelCallback() { // 和實體登記相同：座標已經改了才檢查
            @Override
            public void onMove() {
                TickThread.ensureTickThread(NativeMoveTest.this.world, NativeMoveTest.this.entity.chunkPosition().x(), 0, "Cannot move entity off-main");
            }

            @Override
            public void onRemove(final Entity.RemovalReason reason) {}
        });
    }

    @AfterEach
    void stop() throws Exception {
        active(false);
        for (final String name : new String[] {"BORROWERS", "LISTENERS", "REPORTED"}) {
            final Field field = NativeAccess.class.getDeclaredField(name);
            field.setAccessible(true);
            ((Set<?>)field.get(null)).clear();
        }
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    /** 實體登記在這個區域。 */
    private boolean isHome(final TickRegionData region) {
        return this.entity != null && region == this.regions.getRegionAtUnsynchronised(this.entity.moonrise$getSectionX(), 0).getData();
    }

    private RegionizedWorldData data(final boolean here) {
        try {
            final RegionizedWorldData data = (RegionizedWorldData)unsafe.allocateInstance(RegionizedWorldData.class);
            final ReferenceList<Entity> entities = new ReferenceList<>(new Entity[0]);
            if (here) {
                entities.add(this.entity);
            }
            put(data, RegionizedWorldData.class, "allEntities", entities);
            put(data, RegionizedWorldData.class, "lightcone$tracker", new TrackerPass("測試"));
            return data;
        } catch (final Exception e) {
            throw new AssertionError(e);
        }
    }

    private void configure(final boolean borrow) throws Exception {
        final Path file = this.dir.resolve(borrow + ".yml");
        Files.writeString(file, "plugins:\n  borrow-regions: " + borrow + "\n");
        LightConeConfig.load(file);
    }

    private static void active(final boolean value) throws Exception {
        final Field field = PluginTiers.class.getDeclaredField("active");
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    private interface Body {
        void run() throws Exception;
    }

    /** 在 chunkX 所在的區域裡執行，實體登記在 0。{@link #GLOBAL} 是全域執行緒，沒有目前區域。 */
    private void inRegion(final int chunkX, final Body body) throws Exception {
        final Throwable[] failure = {null};
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region =
            chunkX == GLOBAL ? null : this.regions.getRegionAtUnsynchronised(chunkX, 0);
        final TickThread thread = new TickThread(() -> {
            RegionAccess.beginRegion(region, region == null ? "全域" : region);
            PluginContext.current().region = region;
            PluginContext.current().worldData = region == null ? null : this.data(chunkX == 0);
            try {
                body.run();
            } catch (final Throwable thrown) {
                failure[0] = thrown;
            } finally {
                PluginContext.current().region = region;
                RegionAccess.releaseBorrowed();
                RegionAccess.endRegion();
            }
        }, "NativeMoveTest " + chunkX);
        thread.start();
        thread.join(10_000L);
        assertFalse(thread.isAlive(), "沒有做完");
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    @Test
    void 借不到權杖時不改變座標() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread other = new TickThread(() -> {
            RegionAccess.beginRegion(null, "別人");
            PluginCalls.GATE.enter("別人");
            held.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            }
            PluginCalls.GATE.exit();
            RegionAccess.releaseBorrowed();
            RegionAccess.endRegion();
        }, "別人");
        other.start();
        held.await();
        try {
            this.inRegion(0, () -> assertThrows(NotOwnedException.class, () -> plugin.apply(this.entity)));
        } finally {
            release.countDown();
            other.join();
        }
        this.assertUntouched();
    }

    @Test
    void 已經放棄或拿著區塊系統的鎖時也不改變座標() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        this.inRegion(0, () -> {
            final PluginContext context = PluginContext.current();
            context.lent = true;
            NativeAccess.giveUp(context);
            assertThrows(NotOwnedException.class, () -> plugin.apply(this.entity));
            context.lent = false;
            context.gaveUp = false;
            context.areaLocks = 1;
            assertThrows(NotOwnedException.class, () -> plugin.apply(this.entity));
            context.areaLocks = 0;
        });
        this.assertUntouched();
    }

    /** 目的地是自己的區域，實體卻在別的區域。只檢查目的地的話會改到一半。 */
    @Test
    void 目的地是自己的區域時也要先取得實體所在的區域() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        this.inRegion(FAR, () -> {
            PluginContext.current().areaLocks = 1;
            assertThrows(NotOwnedException.class, () -> plugin.apply(this.entity));
            PluginContext.current().areaLocks = 0;
        });
        this.assertUntouched();
    }

    @Test
    void 核心自己移動或關閉開關時照原本的流程() throws Exception {
        this.inRegion(0, () -> {
            assertEquals(DirectMoves.Next.CHECK, DirectMoves.before(this.entity, FAR * 16 + 8.0, 64.0, 8.0));
            assertFalse(PluginCalls.GATE.hasToken());
        });
        this.configure(false);
        final UnaryOperator<Object> plugin = plugin();
        this.inRegion(0, () -> assertThrows(NotOwnedException.class, () -> plugin.apply(this.entity)));
        assertEquals(FAR, this.entity.chunkPosition().x(), "原本是改了座標之後才檢查");
    }

    @Test
    void 做完之後恢復原本的狀態而且例外的種類一致() throws Exception {
        this.inRegion(0, () -> {
            final PluginContext context = PluginContext.current();
            context.suspended = true;
            assertTrue(NativeAccess.perform(PluginContext::inPluginCode));
            assertTrue(context.suspended);
            assertEquals(0, context.depth);
            context.suspended = false;
            assertThrows(NotOwnedException.class, () -> NativeAccess.perform(() -> {
                throw new CrossRegionConflictException("Mover", "等不到");
            }));
            assertTrue(context.gaveUp);
            assertEquals(0, context.depth);
            context.depth = 1; // 外層是排隊的外掛，由它的相容層處理
            assertThrows(CrossRegionConflictException.class, () -> NativeAccess.perform(() -> {
                throw new CrossRegionConflictException("Mover", "等不到");
            }));
            context.depth = 0;
        });
    }

    /** 載入期間核心會檢查別的位置。換回原本的區域的話，借來的區域就沒有人執行載入工作。 */
    @Test
    void 等待借來的區域載入區塊時不會換回原本的區域() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        final ThreadedRegion<TickRegionData, TickRegionSectionData> far = this.regions.getRegionAtUnsynchronised(FAR, 0);
        this.inRegion(0, () -> {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> home = TickRegionScheduler.getCurrentRegion();
            final Supplier<Object> load = () -> {
                assertFalse(RegionAccess.mustVisit(this.world, 0, 0)); // 自己的區域照原本的方式等
                assertTrue(RegionAccess.mustVisit(this.world, FAR, 0));
                return RegionAccess.visit(this.world, FAR, 0, () -> {
                    assertFalse(RegionAccess.mustVisit(this.world, FAR, 0));
                    TickThread.isTickThreadFor(this.world, 0, 0);
                    assertSame(far, TickRegionScheduler.getCurrentRegion());
                    return "載入";
                });
            };
            assertFalse(RegionAccess.mustVisit(this.world, FAR, 0)); // 核心自己呼叫時照樣丟出例外
            assertEquals("載入", plugin.apply(load));
            assertTrue(TickThread.isTickThreadFor(this.world, 0, 0));
            assertSame(home, TickRegionScheduler.getCurrentRegion());
            assertEquals("載入", plugin.apply(load)); // 已經取得過
        });
        this.configure(false);
        this.inRegion(0, () -> assertEquals(false, plugin.apply((Supplier<Object>)() -> RegionAccess.mustVisit(this.world, FAR, 0))));
    }

    /** 目的地沒有實體，也不需要真的建立區塊。 */
    private static final class NoChunks extends EntityLookup {
        private NoChunks() {
            super(null, null);
        }

        @Override public ChunkEntitySlices getChunk(final int chunkX, final int chunkZ) { return null; }
        @Override public ChunkEntitySlices getOrCreateChunk(final int chunkX, final int chunkZ) { return null; }
        @Override public boolean canRemoveEntity(final Entity entity) { return true; }
        @Override protected Boolean blockTicketUpdates() { return null; }
        @Override protected void setBlockTicketUpdates(final Boolean value) {}
        @Override protected void checkThread(final int chunkX, final int chunkZ, final String reason) {}
        @Override protected void checkThread(final Entity entity, final String reason) {}
        @Override protected ChunkEntitySlices createEntityChunk(final int chunkX, final int chunkZ, final boolean transientChunk) { return null; }
        @Override protected void onEmptySlices(final int chunkX, final int chunkZ) {}
        @Override protected void entitySectionChangeCallback(final Entity entity, final int oldSectionX, final int oldSectionY, final int oldSectionZ,
            final int newSectionX, final int newSectionY, final int newSectionZ) {}
        @Override protected void addEntityCallback(final Entity entity) {}
        @Override protected void removeEntityCallback(final Entity entity) {}
        @Override protected void entityStartLoaded(final Entity entity) {}
        @Override protected void entityEndLoaded(final Entity entity) {}
        @Override protected void entityStartTicking(final Entity entity) {}
        @Override protected void entityEndTicking(final Entity entity) {}
        @Override protected boolean screenEntity(final Entity entity, final boolean fromDisk, final boolean event) { return true; }
    }

    /** 和實體登記相同的檢查。記下寫入座標時的目前區域。 */
    private final class Registered implements EntityInLevelCallback {
        private final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> written = new ArrayList<>();

        @Override
        public int lightcone$beforeMove() {
            final Entity entity = NativeMoveTest.this.entity;
            if (TickThread.isTickThreadFor(entity)) {
                return ForeignMoves.ALLOW;
            }
            TickThread.ensureTickThread(entity, "Cannot move entity off-main");
            return ForeignMoves.acquired(entity, this);
        }

        @Override
        public void onMove() {
            this.written.add(TickRegionScheduler.getCurrentRegion());
        }

        @Override
        public void onRemove(final Entity.RemovalReason reason) {}
    }

    private Registered register() throws Exception {
        put(this.world, Level.class, "entityLookup", unsafe.allocateInstance(NoChunks.class));
        put(this.entity, Entity.class, "dimensions", EntityTypes.ARMOR_STAND.getDimensions());
        this.regions.addChunk(-FAR, 0);
        final Registered registered = new Registered();
        this.entity.setLevelCallback(registered);
        return registered;
    }

    /** 取得兩邊之後，目前區域是目的地。這時再確認一次擁有權會換回出發的那一邊，換來換去永遠不會寫入。 */
    @Test
    void 借到兩邊的區域後直接寫入座標() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        for (final int home : new int[] {-FAR, 0, FAR}) {
            this.start();
            final Registered registered = this.register();
            this.inRegion(home, () -> plugin.apply(this.entity));
            assertEquals(new Vec3(FAR * 16 + 8.0, 64.0, 8.0), this.entity.position());
            assertEquals(List.of(this.regions.getRegionAtUnsynchronised(FAR, 0)), registered.written, "寫入時目前區域是目的地，從 " + home);
        }
    }

    @Test
    void 排隊的外掛把實體移到別的區域時直接寫入座標() throws Exception {
        for (final int home : new int[] {GLOBAL, -FAR, 0, FAR}) {
            this.start();
            final Registered registered = this.register();
            this.inRegion(home, () -> {
                final PluginCalls.Scope queued = PluginCalls.begin("排隊", false);
                this.entity.setPosRaw(FAR * 16 + 8.0, 64.0, 8.0, false);
                PluginCalls.exit(queued);
            });
            assertEquals(new Vec3(FAR * 16 + 8.0, 64.0, 8.0), this.entity.position());
            assertEquals(List.of(this.regions.getRegionAtUnsynchronised(FAR, 0)), registered.written, "寫入時目前區域是目的地，從 " + home);
        }
    }

    /** 實體和目的地都在另一個區域，不算跨區。 */
    @Test
    void 在別的區域裡移動時先換到那個區域() throws Exception {
        final Registered registered = this.register();
        put(this.entity, Entity.class, "position", new Vec3(FAR * 16 - 8.0, 64.0, 8.0));
        put(this.entity, Entity.class, "blockPosition", BlockPos.containing(this.entity.position()));
        put(this.entity, Entity.class, "chunkPosition", new ChunkPos(FAR - 1, 0));
        this.entity.moonrise$setSectionX(FAR - 1);
        this.regions.addChunk(FAR - 1, 0);
        this.inRegion(-FAR, () -> {
            final PluginCalls.Scope queued = PluginCalls.begin("排隊", false);
            this.entity.setPosRaw(FAR * 16 + 8.0, 64.0, 8.0, false);
            PluginCalls.exit(queued);
        });
        assertEquals(new Vec3(FAR * 16 + 8.0, 64.0, 8.0), this.entity.position());
        assertEquals(List.of(this.regions.getRegionAtUnsynchronised(FAR, 0)), registered.written);
    }

    private record Empty() implements Packet<PacketListener> {
        @Override
        public PacketType<? extends Packet<PacketListener>> type() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void handle(final PacketListener listener) {
            throw new UnsupportedOperationException();
        }
    }

    /** 外掛接管的連線：交給網路執行緒之前，先在目前的執行緒執行外掛的監聽器。 */
    private static Connection intercepted(final Runnable listener) throws Exception {
        ConnectionBatchTest.configuration();
        final ClassLoader plugin = new ClassLoader(NativeMoveTest.class.getClassLoader()) {};
        final Object loop = Proxy.newProxyInstance(plugin, new Class<?>[] {EventLoop.class}, (proxy, method, args) -> switch (method.getName()) {
            case "inEventLoop" -> false;
            case "execute" -> {
                listener.run();
                yield null;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
        final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.channel = (Channel)Proxy.newProxyInstance(plugin, new Class<?>[] {Channel.class}, (proxy, method, args) -> switch (method.getName()) {
            case "isOpen" -> true;
            case "eventLoop" -> loop;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        connection.preparing = false;
        return connection;
    }

    /** 排隊的外掛生成穿著裝備的生物時，核心會在加入世界的途中送出封包。之後的步驟要繼續在原本的區域做。 */
    @Test
    void 外掛的封包監聽器換到別的區域之後要換回來() throws Exception {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> far = this.regions.getRegionAtUnsynchronised(FAR, 0);
        final int[] heard = {0};
        final Connection connection = intercepted(() -> {
            assertTrue(RegionAccess.claim(this.world, FAR, 0));
            assertSame(far, TickRegionScheduler.getCurrentRegion());
            heard[0]++;
        });
        this.inRegion(0, () -> {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> home = TickRegionScheduler.getCurrentRegion();
            final PluginCalls.Scope queued = PluginCalls.begin("排隊", false);
            connection.send(new Empty());
            assertSame(home, TickRegionScheduler.getCurrentRegion(), "在排隊的外掛裡");
            assertTrue(RegionAccess.claim(this.world, FAR, 0));
            connection.send(new Empty());
            assertSame(far, TickRegionScheduler.getCurrentRegion(), "外掛自己換過去的不變");
            PluginCalls.exit(queued);
            assertSame(home, TickRegionScheduler.getCurrentRegion());
            connection.send(new Empty()); // 外掛結束了，但獨占保留到這次執行結束
            assertSame(home, TickRegionScheduler.getCurrentRegion(), "核心還持有獨占");
        });
        assertEquals(3, heard[0]);
    }

    @Test
    void 標示支援的外掛在途中取得權利之後要換回來() throws Exception {
        final UnaryOperator<Object> plugin = plugin();
        final ThreadedRegion<TickRegionData, TickRegionSectionData> far = this.regions.getRegionAtUnsynchronised(FAR, 0);
        final Connection connection = intercepted(() -> plugin.apply((Supplier<Object>)() -> {
            assertTrue(NativeAccess.claim(this.world, FAR, 0));
            assertSame(far, TickRegionScheduler.getCurrentRegion());
            return null;
        }));
        this.inRegion(0, () -> {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> home = TickRegionScheduler.getCurrentRegion();
            for (int i = 0; i < 2; i++) { // 第二次已經取得過
                connection.send(new Empty());
                assertSame(home, TickRegionScheduler.getCurrentRegion());
            }
        });
    }

    /** 核心在外掛裡執行別的外掛的物件時，剩下的步驟也要在原本的區域做。 */
    @Test
    void 在外掛裡執行別的外掛的物件之後要換回來() throws Exception {
        final Object target = plugin();
        final ThreadedRegion<TickRegionData, TickRegionSectionData> far = this.regions.getRegionAtUnsynchronised(FAR, 0);
        this.inRegion(0, () -> {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> home = TickRegionScheduler.getCurrentRegion();
            final PluginCalls.Scope queued = PluginCalls.begin("排隊", false);
            final PluginCalls.Scope scope = PluginCalls.enterObject(target);
            assertTrue(RegionAccess.claim(this.world, FAR, 0));
            assertSame(far, TickRegionScheduler.getCurrentRegion());
            PluginCalls.leaveObject(scope, target);
            assertSame(home, TickRegionScheduler.getCurrentRegion());
            assertTrue(PluginContext.inPluginCode());
            PluginCalls.exit(queued);
        });
    }

    /** 沒有記下區域的呼叫裡，別人的監聽器可能替目前的執行緒取得獨占。 */
    @Test
    void 途中才由別人取得獨占時也要換回來() throws Exception {
        this.inRegion(0, () -> {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> home = TickRegionScheduler.getCurrentRegion();
            final PluginCalls.Scope held = PluginCalls.held();
            assertNull(held);
            final PluginCalls.Scope queued = PluginCalls.begin("排隊", false);
            assertTrue(RegionAccess.claim(this.world, FAR, 0));
            PluginCalls.exit(queued);
            assertTrue(RegionAccess.claim(this.world, FAR, 0));
            PluginCalls.leave(held);
            assertSame(home, TickRegionScheduler.getCurrentRegion());
        });
    }

    private void assertUntouched() {
        assertEquals(HERE, this.entity.position());
        assertEquals(new ChunkPos(0, 0), this.entity.chunkPosition());
        assertEquals(BlockPos.containing(HERE), this.entity.blockPosition());
    }

    private static final class Keep implements RegionizedData.RegioniserCallback<RegionizedWorldData> {
        @Override public void merge(final RegionizedWorldData from, final RegionizedWorldData into, final long fromTickOffset) {}
        @Override public void split(final RegionizedWorldData from, final int chunkToRegionShift, final Long2ReferenceOpenHashMap<RegionizedWorldData> regionToData, final ReferenceOpenHashSet<RegionizedWorldData> dataSet) {}
    }

    private static final class Callbacks implements ThreadedRegionizer.RegionCallbacks<TickRegionData, TickRegionSectionData> {
        @Override public TickRegionSectionData createNewSectionData(final int x, final int z, final int shift) { return null; }
        @Override public TickRegionData createNewData(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {
            try {
                final TickRegionData data = (TickRegionData)unsafe.allocateInstance(TickRegionData.class);
                put(data, TickRegionData.class, "world", region.regioniser.world);
                put(data, TickRegionData.class, "regionizedData", new Reference2ReferenceOpenHashMap<>());
                return data;
            } catch (final Exception e) {
                throw new AssertionError(e);
            }
        }
        @Override public void onRegionCreate(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {}
        @Override public void onRegionDestroy(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {}
        @Override public void onRegionActive(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {}
        @Override public void onRegionInactive(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {}
        @Override public void preMerge(final ThreadedRegion<TickRegionData, TickRegionSectionData> from, final ThreadedRegion<TickRegionData, TickRegionSectionData> into) {}
        @Override public void preSplit(final ThreadedRegion<TickRegionData, TickRegionSectionData> from, final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> into) {}
    }
}
