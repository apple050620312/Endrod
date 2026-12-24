package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import lightcone.config.LightConeConfig;
import lightcone.region.NotOwnedException;
import java.io.InputStream;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 標示支援的外掛在錯誤的執行緒存取世界時，什麼情況可以取得別的區域。 */
class NativeAccessTest {

    @TempDir
    Path dir;

    /** 由外掛的類別載入器載入，模擬外掛呼叫核心。 */
    public static final class Caller implements Supplier<String>, Consumer<Supplier<String>>, Listener, EventExecutor {
        private Supplier<String> next;
        private String result;

        @Override
        public void accept(final Supplier<String> next) {
            this.next = next;
        }

        @Override
        public void execute(final Listener listener, final Event event) {
            this.result = this.get();
        }

        @Override
        public String toString() {
            return this.result;
        }

        @Override
        public String get() {
            if (this.next != null) {
                return this.next.get();
            }
            try {
                final var begin = NativeAccess.class.getDeclaredMethod("begin");
                begin.setAccessible(true);
                return String.valueOf(begin.invoke(null));
            } catch (final ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }

    private abstract static class Loader extends ClassLoader implements ConfiguredPluginClassLoader {
        Loader(final ClassLoader parent) {
            super(parent);
        }
    }

    private static Supplier<String> plugin(final PluginDescriptionFile meta) throws Exception {
        final String name = Caller.class.getName();
        final ClassLoader loader = new Loader(NativeAccessTest.class.getClassLoader()) {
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
        @SuppressWarnings("unchecked")
        final Supplier<String> caller = (Supplier<String>)loader.loadClass(name).getConstructor().newInstance();
        return caller;
    }

    private void configure(final boolean borrow) throws Exception {
        final Path file = this.dir.resolve(borrow + ".yml");
        Files.writeString(file, "plugins:\n  borrow-regions: " + borrow + "\n");
        LightConeConfig.load(file);
    }

    private static void active(final boolean value) throws Exception {
        final Field active = PluginTiers.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(null, value);
    }

    @BeforeEach
    void start() throws Exception {
        this.configure(true);
        active(true);
    }

    @AfterEach
    void stop() throws Exception {
        active(false);
        for (final String name : new String[] {"SUGGESTED", "QUEUED"}) {
            final Field field = PluginTiers.class.getDeclaredField(name);
            field.setAccessible(true);
            ((Set<?>)field.get(null)).clear();
        }
        for (final String name : new String[] {"BORROWERS", "LISTENERS", "REPORTED"}) {
            field(name, Set.class).clear();
        }
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private static Supplier<String> plugin() throws Exception {
        return plugin(new PluginDescriptionFile("Native", "1", "x.Main"));
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(final String name, final Class<T> type) throws Exception {
        final Field field = NativeAccess.class.getDeclaredField(name);
        field.setAccessible(true);
        return (T)field.get(null);
    }

    private static Supplier<String> named(final String name) throws Exception {
        return plugin(new PluginDescriptionFile(name, "1", "x.Main"));
    }

    private static Plugin owner(final String name) throws Exception {
        final PluginDescriptionFile meta = new PluginDescriptionFile(name, "1", "x.Main");
        return (Plugin)Proxy.newProxyInstance(NativeAccessTest.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "getPluginMeta", "getDescription" -> meta;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    public static final class Something extends Event {
        private static final HandlerList HANDLERS = new HandlerList();

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }
    }

    /** 觸發事件，由這個外掛的監聽者處理。 */
    private static Supplier<String> event(final Supplier<String> caller, final String name) throws Exception {
        final RegisteredListener listener = new RegisteredListener((Listener)caller, (EventExecutor)caller, EventPriority.NORMAL, owner(name), false);
        return () -> {
            try {
                listener.callEvent(new Something());
            } catch (final EventException e) {
                throw new AssertionError(e);
            }
            return caller.toString();
        };
    }

    /** 另一個區域拿著權杖，直到 {@code release}。 */
    private static Thread holder(final Object region, final CountDownLatch held, final CountDownLatch release) {
        return unit(region, () -> {
            PluginCalls.GATE.enter("別人");
            held.countDown();
            release.await();
            PluginCalls.GATE.exit();
        });
    }

    private static Thread unit(final Object region, final Body body) {
        final TickThread thread = new TickThread(() -> {
            RegionAccess.beginRegion(null, region);
            try {
                body.run();
            } catch (final Exception e) {
                throw new AssertionError(e);
            } finally {
                RegionAccess.releaseBorrowed();
                RegionAccess.endRegion();
            }
        }, region.toString());
        thread.start();
        return thread;
    }

    private static long millis(final Body body) throws Exception {
        final long start = System.nanoTime();
        body.run();
        return (System.nanoTime() - start) / 1_000_000L;
    }

    private interface Body {
        void run() throws Exception;
    }

    /** 在登記過的工作單位裡執行，和全域區域相同。 */
    private static void inUnit(final Body body) throws Exception {
        final Throwable[] failure = {null};
        final TickThread thread = new TickThread(() -> {
            RegionAccess.beginRegion(null, "全域");
            try {
                body.run();
            } catch (final Throwable thrown) {
                failure[0] = thrown;
            } finally {
                RegionAccess.releaseBorrowed();
                RegionAccess.endRegion();
            }
        }, "測試");
        thread.start();
        thread.join();
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    @Test
    void 取得後保留到這個工作單位結束() throws Exception {
        final Supplier<String> plugin = plugin();
        inUnit(() -> {
            assertEquals("true", plugin.get());
            assertTrue(PluginCalls.GATE.hasToken());
            assertTrue(NativeAccess.isLent());
            assertTrue(PluginTiers.mayReachOthers());
            RegionAccess.safepoint();
            assertFalse(PluginCalls.GATE.hasToken());
            assertFalse(NativeAccess.isLent());
            assertEquals("true", plugin.get());
        });
    }

    @Test
    void 玩家離開只算到這個工作單位結束() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap(); // 初始化玩家的類別會用到登錄表
        final Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        final var player = (net.minecraft.server.level.ServerPlayer)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(net.minecraft.server.level.ServerPlayer.class);
        inUnit(() -> {
            final PluginContext context = PluginContext.current();
            assertFalse(NativeAccess.departedNow(context, player.lightcone$departure));
            RegionAccess.departed(player);
            assertTrue(NativeAccess.departedNow(context, player.lightcone$departure));
            assertFalse(RegionAccess.reached(player));
            RegionAccess.safepoint();
            assertFalse(NativeAccess.departedNow(context, player.lightcone$departure));
            assertFalse(RegionAccess.reached(player)); // 堆疊上沒有外掛：是核心碰到的
            assertFalse(PluginCalls.GATE.hasToken());
        });
    }

    @Test
    void 核心自己的錯誤照樣丟出() throws Exception {
        inUnit(() -> {
            assertFalse(NativeAccess.begin());
            assertFalse(PluginCalls.GATE.hasToken());
        });
    }

    @Test
    void 不在工作單位裡或不是區域執行緒時不取得() throws Exception {
        final Supplier<String> plugin = plugin();
        assertEquals("false", plugin.get());
        final String[] result = {null};
        final TickThread thread = new TickThread(() -> result[0] = plugin.get(), "測試");
        thread.start();
        thread.join();
        assertEquals("false", result[0]);
    }

    @Test
    void 持有區塊系統的鎖時不可以等待() throws Exception {
        final Supplier<String> plugin = plugin();
        inUnit(() -> {
            PluginContext.current().areaLocks = 1;
            assertEquals("false", plugin.get());
            PluginContext.current().areaLocks = 0;
        });
    }

    @Test
    void 外掛產生的子類別在開始前先取得權杖() throws Exception {
        final Supplier<String> plugin = plugin(); // 類別由外掛載入，核心直接呼叫它
        inUnit(() -> {
            assertNull(PluginCalls.enterObject(plugin));
            assertFalse(PluginCalls.GATE.hasToken()); // 還沒試過，不影響寫法正確的外掛
            assertEquals("true", plugin.get());
            RegionAccess.safepoint();
            assertNull(PluginCalls.enterObject(plugin)); // 沒有等待，不必重新確認
            assertTrue(PluginCalls.GATE.hasToken());
            RegionAccess.safepoint();
            assertNull(PluginCalls.enterObject(this)); // 核心自己的物件
            assertFalse(PluginCalls.GATE.hasToken());
        });
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread other = holder("別區", held, release);
        held.await();
        inUnit(() -> {
            new Thread(() -> {
                try {
                    Thread.sleep(100L);
                } catch (final InterruptedException e) {
                    throw new AssertionError(e);
                }
                release.countDown();
            }).start();
            final PluginCalls.Scope scope = PluginCalls.enterObject(plugin);
            assertTrue(scope != null, "等待過，要重新確認對象還在");
            assertTrue(PluginCalls.GATE.hasToken());
            PluginCalls.leaveObject(scope, plugin);
            assertTrue(PluginCalls.GATE.hasToken()); // 保留到工作單位結束
        });
        other.join();
    }

    @Test
    void 做到一半時不等權杖並在下一次開始前取得() throws Exception {
        final Supplier<String> plugin = plugin();
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread other = holder("別區", held, release);
        held.await();
        inUnit(() -> {
            NativeAccess.beforeTask(owner("Native"));
            assertFalse(PluginCalls.GATE.hasToken()); // 還沒試過，不影響寫法正確的外掛
            assertTrue(millis(() -> assertEquals("false", plugin.get())) < 500L);
            RegionAccess.safepoint();
            final Thread later = new Thread(() -> {
                try {
                    Thread.sleep(200L);
                } catch (final InterruptedException e) {
                    throw new AssertionError(e);
                }
                release.countDown();
            });
            later.start();
            NativeAccess.beforeTask(owner("Other"));
            assertFalse(PluginCalls.GATE.hasToken());
            NativeAccess.beforeTask(owner("Native"));
            assertTrue(PluginCalls.GATE.hasToken());
            assertEquals("true", plugin.get());
            later.join();
        });
        other.join();
    }

    @Test
    void 開始之前等不到權杖時照常執行() throws Exception {
        final Supplier<String> plugin = plugin();
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        inUnit(() -> assertEquals("true", plugin.get()));
        final Thread other = holder("別區", held, release); // 正在等這個工作做完
        held.await();
        inUnit(() -> {
            final long waited = millis(() -> NativeAccess.beforeTask(owner("Native")));
            assertTrue(waited >= 900L && waited < 3000L, () -> waited + " ms");
            assertFalse(PluginCalls.GATE.hasToken());
            release.countDown();
        });
        other.join();
    }

    @Test
    void 每一層事件的監聽者都要記下() throws Exception {
        final Supplier<String> library = named("Library");
        final Supplier<String> inner = named("Inner");
        final Supplier<String> outer = named("Outer");
        ((Consumer<Supplier<String>>)(Object)inner).accept(library);
        ((Consumer<Supplier<String>>)(Object)outer).accept(event(inner, "Inner"));
        inUnit(() -> assertEquals("true", event(outer, "Outer").get()));
        assertEquals(Set.of("Inner", "Outer"), field("LISTENERS", Set.class));
        assertEquals(Set.of("Library", "Inner", "Outer"), field("BORROWERS", Set.class));
    }

    /** 排隊的外掛已經排隊了，要建議改成排隊的是呼叫它的那一個。 */
    @Test
    void 由排隊的外掛代為存取時說明的是標示支援的那一個() throws Exception {
        final Supplier<String> library = named("Library");
        final Supplier<String> caller = named("Caller");
        ((Consumer<Supplier<String>>)(Object)caller).accept(library);
        final Field queued = PluginTiers.class.getDeclaredField("QUEUED");
        queued.setAccessible(true);
        @SuppressWarnings("unchecked")
        final Set<String> names = (Set<String>)queued.get(null);
        names.add("Library");
        inUnit(() -> assertEquals("true", caller.get()));
        assertEquals(Set.of("Caller"), field("REPORTED", Set.class));
        inUnit(() -> assertEquals("true", library.get())); // 堆疊上只有排隊的外掛
        assertEquals(Set.of("Caller"), field("REPORTED", Set.class));
    }

    @Test
    void 只在工作裡存取過的外掛不影響它的監聽者() throws Exception {
        final Supplier<String> plugin = plugin();
        inUnit(() -> assertEquals("true", plugin.get()));
        assertEquals(Set.of(), field("LISTENERS", Set.class));
        assertFalse(NativeAccess.waitsInEvents());
    }

    @Test
    void 等不到其他區域停下時同一個工作單位只等一次() throws Exception {
        final Supplier<String> plugin = plugin();
        final CountDownLatch running = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread other = unit("別區", () -> {
            running.countDown();
            release.await();
        });
        running.await();
        inUnit(() -> {
            assertEquals("true", plugin.get());
            final BooleanSupplier access = () -> {
                RegionAccess.touch(PluginContext.current(), "別區");
                return true;
            };
            final long first = millis(() -> assertFalse(NativeAccess.claim(access)));
            assertTrue(first >= 900L && first < 3000L, () -> first + " ms");
            final long again = millis(() -> assertFalse(NativeAccess.claim(access)));
            assertTrue(again < 200L, () -> again + " ms");
            release.countDown();
            other.join();
            RegionAccess.safepoint();
            assertEquals("true", plugin.get());
            assertTrue(NativeAccess.claim(access));
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void 權杖因為鎖的循環轉走過就不再存取() throws Exception {
        final Supplier<String> plugin = plugin();
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch token = new CountDownLatch(1);
        final Thread other = unit("別區", () -> {
            lock.lock();
            try {
                locked.countDown();
                token.await();
                PluginCalls.GATE.enter("別人"); // 拿著鎖等權杖，持有權杖的人又在等這把鎖
                PluginCalls.GATE.exit();
            } finally {
                lock.unlock();
            }
        });
        locked.await();
        final Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        final var borrowed = (ThreadedRegionizer.ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData>)
            ((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(ThreadedRegionizer.ThreadedRegion.class);
        final Supplier<String> again = plugin();
        ((Consumer<Supplier<String>>)(Object)again).accept(() -> String.valueOf(RegionAccess.confirm(borrowed)));
        inUnit(() -> {
            assertEquals("true", plugin.get());
            token.countDown();
            assertTrue(NativeAccess.claim(() -> {
                RegionAccess.touch(PluginContext.current(), borrowed);
                return true;
            }));
            assertEquals("true", again.get());
            lock.lock();
            lock.unlock();
            assertEquals("false", again.get()); // 借來的已經是目前區域時，不會再走到 claim
            assertTrue(RegionAccess.confirm(borrowed)); // 核心自己的操作要做完
            final boolean[] reached = {false};
            assertEquals("false", through(plugin(), () -> String.valueOf(NativeAccess.claim(() -> reached[0] = true))));
            assertFalse(reached[0]);
            RegionAccess.safepoint();
            assertEquals("true", plugin.get());
            assertTrue(NativeAccess.claim(() -> true));
        });
        other.join();
    }

    /** 外掛呼叫 {@code core}。 */
    @SuppressWarnings("unchecked")
    private static String through(final Supplier<String> plugin, final Supplier<String> core) {
        ((Consumer<Supplier<String>>)(Object)plugin).accept(core);
        return plugin.get();
    }

    /** 箱子被破壞到一半，掉落物的事件裡轉走權杖：剩下的物品要掉完，監聽者與外掛之後的存取才要拒絕。 */
    @Test
    void 權杖轉走之前開始的核心操作等歸還之後做完() throws Exception {
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch token = new CountDownLatch(1);
        final Thread other = unit("別區", () -> {
            lock.lock();
            try {
                locked.countDown();
                token.await();
                PluginCalls.GATE.keepToken("別人");
            } finally {
                lock.unlock();
            }
            Thread.sleep(300L); // 放開鎖之後，權杖留到工作單位結束
        });
        locked.await();
        @SuppressWarnings("unchecked")
        final ThreadedRegionizer.ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData> borrowed = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Supplier<String> plugin = plugin();
        final Supplier<String> listener = plugin();
        final Supplier<String> nested = plugin();
        final BooleanSupplier access = () -> {
            RegionAccess.touch(PluginContext.current(), borrowed);
            return true;
        };
        final Supplier<String> fresh = () -> NativeAccess.claim(access) + " " + RegionAccess.confirm(borrowed);
        inUnit(() -> {
            assertEquals("true", plugin.get());
            assertEquals("做完", through(plugin, () -> {
                token.countDown();
                assertTrue(NativeAccess.claim(access)); // 第一個掉落物，對方拿著鎖等權杖
                assertEquals("false false", through(listener, () -> {
                    lock.lock();
                    lock.unlock();
                    return through(nested, fresh);
                }));
                assertTrue(RegionAccess.confirm(borrowed), "要等對方歸還");
                assertTrue(NativeAccess.claim(access));
                assertEquals("false false", through(listener, fresh)); // 下一個掉落物的事件
                assertTrue(NativeAccess.claim(access), "監聽者被拒絕不影響核心");
                return "做完";
            }));
            assertEquals("false false", through(plugin, fresh));
        });
        other.join();
    }

    /** 拿著鎖的人就在正被操作的區域裡，歸還權杖之後手上的操作還沒做完。這次等待不受外掛的等待上限影響。 */
    @Test
    void 核心替外掛載入別區的區塊時照排隊外掛的規則等() throws Exception {
        final Supplier<String> plugin = plugin();
        inUnit(() -> {
            assertEquals("true", plugin.get());
            assertFalse(PluginContext.inPluginCode());
            assertEquals("載入", NativeAccess.perform(() -> {
                assertTrue(PluginContext.inPluginCode()); // 否則載入期間的檢查會換回原本的區域
                return "載入";
            }));
            assertFalse(PluginContext.inPluginCode());
            assertThrows(NotOwnedException.class, () -> NativeAccess.perform(() -> {
                throw new CrossRegionConflictException("外掛", "等不到");
            }));
            assertFalse(PluginContext.inPluginCode());
            assertEquals("false", plugin.get()); // 之後不可以再借用
        });
    }

    @Test
    void 做到一半的核心操作等得比外掛久() throws Exception {
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch ready = new CountDownLatch(2);
        final CountDownLatch token = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        final ThreadedRegionizer.ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData> borrowed = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Thread slow = unit("別區", () -> { // 用掉大部分的等待上限
            ready.countDown();
            token.await();
            Thread.sleep(700L);
        });
        final TickThread other = new TickThread(() -> {
            RegionAccess.beginRegion(null, borrowed);
            lock.lock();
            try {
                ready.countDown();
                token.await();
                PluginCalls.GATE.enter("別人");
                PluginCalls.GATE.exit();
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            } finally {
                lock.unlock();
            }
            try {
                Thread.sleep(700L);
            } catch (final InterruptedException e) {
                throw new AssertionError(e);
            } finally {
                RegionAccess.endRegion();
            }
        }, "拿著鎖");
        other.start();
        ready.await();
        final Supplier<String> plugin = plugin();
        final Supplier<String> listener = plugin();
        final BooleanSupplier access = () -> {
            RegionAccess.touch(PluginContext.current(), borrowed);
            return true;
        };
        inUnit(() -> {
            assertEquals("true", plugin.get());
            assertEquals("做完", through(plugin, () -> {
                token.countDown();
                assertTrue(NativeAccess.claim(access));
                through(listener, () -> {
                    lock.lock();
                    lock.unlock();
                    return "";
                });
                assertTrue(NativeAccess.claim(access));
                return "做完";
            }));
        });
        slow.join();
        other.join();
    }

    /** 監聽者去碰還沒停住的區域而等不到，外層做到一半的操作手上的區域仍然停著。 */
    @Test
    void 監聽者等不到別的區域不影響外層的核心操作() throws Exception {
        final Supplier<String> plugin = plugin();
        final Supplier<String> listener = plugin();
        final BooleanSupplier access = () -> {
            RegionAccess.touch(PluginContext.current(), "別區");
            return true;
        };
        final Supplier<String> fresh = () -> String.valueOf(NativeAccess.claim(access));
        inUnit(() -> {
            assertEquals("true", plugin.get());
            assertEquals("做完", through(plugin, () -> {
                assertTrue(NativeAccess.claim(access));
                assertEquals("false", through(listener, () -> String.valueOf(NativeAccess.claim(() -> {
                    throw new CrossRegionConflictException("測試", "等不到");
                }))));
                assertTrue(NativeAccess.claim(access));
                return "做完";
            }));
            assertEquals("false", through(plugin, fresh));
            RegionAccess.safepoint();
            assertEquals("true", plugin().get());
            assertEquals("true", through(plugin, fresh));
        });
    }

    private static <T> T blank(final Class<T> type) throws Exception {
        final Field unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        unsafe.setAccessible(true);
        return type.cast(((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(type));
    }

    /** 外掛取得別的區域之後，目前區域就換成那一個。 */
    @SuppressWarnings("unchecked")
    private static Runnable moves(final Supplier<String> plugin, final Object region) throws Exception {
        final RegionizedWorldData data = blank(RegionizedWorldData.class);
        return () -> {
            assertTrue(NativeAccess.isLent() || plugin.get().equals("true"));
            RegionAccess.touch(PluginContext.current(), region);
            TickRegionScheduler.lightcone$switchRegion((ThreadedRegionizer.ThreadedRegion<TickRegions.TickRegionData, TickRegions.TickRegionSectionData>)region, data);
        };
    }

    @Test
    void 回呼結束後換回原本的區域() throws Exception {
        final Supplier<String> plugin = plugin();
        final Object first = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Object second = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Runnable far = moves(plugin, first);
        final Runnable farther = moves(plugin(), second);
        final Consumer<Runnable> teleported = PluginCalls.callback(Runnable::run); // teleportAsync 完成時
        inUnit(() -> {
            PluginCallbacks.run(null, far); // 自訂生物 AI 的 start、stop、tick
            assertNull(TickRegionScheduler.getCurrentRegion());
            RegionAccess.safepoint();
            teleported.accept(far);
            assertNull(TickRegionScheduler.getCurrentRegion());
            RegionAccess.safepoint();
            far.run();
            PluginCallbacks.run(null, farther); // 外層還在別的區域做事，要換回那裡，不是出發的地方
            assertSame(first, TickRegionScheduler.getCurrentRegion());
            teleported.accept(farther);
            assertSame(first, TickRegionScheduler.getCurrentRegion());
        });
    }

    @Test
    void 配方的自訂條件結束後換回原本的區域() throws Exception {
        final Object first = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Object second = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Runnable far = moves(plugin(), first);
        final Runnable farther = moves(plugin(), second);
        final Predicate<ItemStack> outer = PluginCallbacks.recipeCondition(this, stack -> { far.run(); return true; });
        final Predicate<ItemStack> inner = PluginCallbacks.recipeCondition(this, stack -> { farther.run(); return true; });
        assertFalse(PluginCallbacks.hasRecipeConditions()); // 沒有排隊的外掛，熔爐不必先取得權杖
        inUnit(() -> {
            assertTrue(outer.test(null));
            assertNull(TickRegionScheduler.getCurrentRegion());
            RegionAccess.safepoint();
            far.run();
            assertTrue(inner.test(null));
            assertSame(first, TickRegionScheduler.getCurrentRegion());
        });
        this.configure(false);
        final Predicate<ItemStack> same = stack -> true;
        assertSame(same, PluginCallbacks.recipeCondition(this, same));
    }

    /** 外掛還在別的區域做事時，補全指令、關閉畫面等入口沒有執行外掛，也不可以先換回去。 */
    @Test
    void 取得期間經過沒有排隊的入口不會提早換回() throws Exception {
        final Object first = blank(ThreadedRegionizer.ThreadedRegion.class);
        final Runnable far = moves(plugin(), first);
        final CommandNode<Object> node = LiteralArgumentBuilder.literal("x").build();
        final ChestMenu menu = blank(ChestMenu.class);
        final Field slots = AbstractContainerMenu.class.getDeclaredField("slots");
        slots.setAccessible(true);
        slots.set(menu, NonNullList.create());
        inUnit(() -> {
            assertNull(PluginCalls.enterNode(node));
            assertNull(PluginCalls.enterMenu(menu));
            assertNull(PluginCalls.held());
            far.run();
            PluginCalls.leave(PluginCalls.enterNode(node));
            assertSame(first, TickRegionScheduler.getCurrentRegion());
            PluginCalls.leave(PluginCalls.enterMenu(menu));
            assertSame(first, TickRegionScheduler.getCurrentRegion());
            PluginCalls.leave(PluginCalls.held());
            assertSame(first, TickRegionScheduler.getCurrentRegion());
        });
    }

    /** 等鎖的執行緒算是停住，別人可以取得獨占；但它手上的事還沒做完，所以別人不可以碰它的區域。 */
    @Test
    void 回呼卡在鎖上時別人不可以使用它的區域() throws Exception {
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch locked = new CountDownLatch(1);
        final AtomicReference<Throwable> refused = new AtomicReference<>();
        final Thread other = unit("別區", () -> {
            PluginCalls.GATE.enter("別人");
            lock.lock();
            try {
                locked.countDown();
                while (!lock.hasQueuedThreads()) {
                    Thread.onSpinWait();
                }
                PluginCalls.GATE.touchForeign("全域");
            } catch (final RuntimeException e) {
                refused.set(e);
            } finally {
                lock.unlock();
                PluginCalls.GATE.exit();
            }
        });
        locked.await();
        inUnit(() -> PluginCallbacks.run(null, () -> {
            lock.lock();
            lock.unlock();
        }));
        other.join();
        assertTrue(refused.get() instanceof CrossRegionConflictException, String.valueOf(refused.get()));
    }

    @Test
    void 關閉時和原本相同() throws Exception {
        this.configure(false);
        final Supplier<String> plugin = plugin();
        inUnit(() -> assertEquals("false", plugin.get()));
    }
}
