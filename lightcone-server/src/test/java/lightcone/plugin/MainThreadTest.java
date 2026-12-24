package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 排隊的外掛在不同區域的執行緒上，看到的主執行緒與 {@link ThreadLocal} 要和 Paper 相同。 */
class MainThreadTest {

    private static final String SAMPLES = "lightcone.plugin.MainThreadSamples";

    @TempDir
    Path dir;
    private PluginDescriptionFile meta;
    private Thread server;

    /** 和外掛的載入器一樣，載入時改寫。 */
    private static final class Loader extends ClassLoader {
        private final PluginDescriptionFile meta;

        Loader(final PluginDescriptionFile meta) {
            super(MainThreadTest.class.getClassLoader());
            this.meta = meta;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(SAMPLES)) {
                return super.loadClass(name, resolve);
            }
            synchronized (this.getClassLoadingLock(name)) {
                final Class<?> loaded = this.findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                final byte[] code = PaperView.rewrite(this.meta, bytes(name));
                return this.defineClass(name, code, 0, code.length);
            }
        }
    }

    private static byte[] bytes(final String name) {
        try (InputStream in = MainThreadTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
            return in.readAllBytes();
        } catch (final IOException e) {
            throw new AssertionError(e);
        }
    }

    @BeforeEach
    void start() throws Exception {
        this.configure(true);
        this.meta = new PluginDescriptionFile(new StringReader("name: threads\nversion: '1'\nmain: detect.Main\n"));
        assertTrue(PluginTiers.admit(this.meta));
        // 啟動完就睡著的伺服器執行緒
        final CountDownLatch bound = new CountDownLatch(1);
        this.server = new TickThread(() -> {
            MainThread.bind(Thread.currentThread());
            bound.countDown();
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (final InterruptedException e) {
                // 測試結束
            }
        }, "Server thread");
        this.server.setDaemon(true);
        this.server.start();
        assertTrue(bound.await(10L, TimeUnit.SECONDS));
    }

    @AfterEach
    void stop() throws Exception {
        this.server.interrupt();
        this.server.join();
        final Field queued = PluginTiers.class.getDeclaredField("QUEUED");
        queued.setAccessible(true);
        ((Set<?>)queued.get(null)).clear();
        final Field active = PluginTiers.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(null, false);
        for (final String name : new String[] {"main", "replaced"}) {
            final Field field = MainThread.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(null, field.getType() == boolean.class ? Boolean.FALSE : null);
        }
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private void configure(final boolean shared) throws IOException {
        final Path file = this.dir.resolve(shared + ".yml");
        Files.writeString(file, "plugins:\n  shared-main-thread: " + shared + "\n");
        LightConeConfig.load(file);
    }

    @SuppressWarnings("unchecked")
    private Function<String, Object> plugin() throws Exception {
        return (Function<String, Object>)new Loader(this.meta).loadClass(SAMPLES).getConstructor().newInstance();
    }

    /** 每次都在新的區域執行緒上以排隊外掛的身分執行。 */
    private static <T> T event(final Callable<T> code) throws Exception {
        return region(() -> {
            final PluginCalls.Scope scope = PluginCalls.begin("threads", false);
            try {
                return code.call();
            } finally {
                PluginCalls.exit(scope);
            }
        }).get(30L, TimeUnit.SECONDS);
    }

    private static <T> CompletableFuture<T> region(final Callable<T> code) {
        final CompletableFuture<T> result = new CompletableFuture<>();
        new TickThread(() -> {
            try {
                result.complete(code.call());
            } catch (final Throwable e) {
                result.completeExceptionally(e);
            }
        }, "region").start();
        return result;
    }

    @Test
    void 每個區域都看到同一條主執行緒() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        assertSame(this.server, event(() -> plugin.apply("remember")));
        assertEquals(true, event(() -> plugin.apply("same")));
        assertSame(this.server, event(() -> plugin.apply("reference")));
        assertEquals("Server thread", event(() -> plugin.apply("name")));
        assertEquals(this.server.threadId(), event(() -> plugin.apply("id")));
        assertEquals(true, event(() -> plugin.apply("alive")));
        assertEquals(true, event(() -> plugin.apply("holds")));
    }

    @Test
    void 外掛自己的執行緒不是主執行緒() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        event(() -> plugin.apply("remember"));
        assertEquals(false, CompletableFuture.supplyAsync(() -> plugin.apply("same")).get());
        assertSame(Thread.currentThread(), plugin.apply("current"));
        // 事件進行中，外掛另外開的執行緒與回呼
        assertEquals(false, event(() -> CompletableFuture.supplyAsync(() -> plugin.apply("same")).get()));
        // 區域執行緒沒有在執行排隊的外掛
        assertEquals(false, region(() -> plugin.apply("same")).get());
    }

    @Test
    void 關閉時和標示支援的外掛都不改寫() throws Exception {
        final byte[] original = bytes(SAMPLES);
        final PluginDescriptionFile other = new PluginDescriptionFile("supported", "1", "detect.Main");
        assertSame(original, PaperView.rewrite(other, original));
        assertNotSame(original, PaperView.rewrite(this.meta, original));
        this.configure(false);
        assertSame(original, PaperView.rewrite(this.meta, original));
        final Function<String, Object> plugin = this.plugin();
        event(() -> plugin.apply("remember"));
        assertEquals(false, event(() -> plugin.apply("same")));
        event(() -> plugin.apply("store"));
        assertEquals(List.of("null", "null", "[]", 1, "null"), event(() -> plugin.apply("locals")));
    }

    @Test
    void 堆疊的位置和原本相同() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        final Object expected = new MainThreadSamples().apply("caller");
        assertEquals("getStackTrace called caller", expected);
        assertEquals(expected, event(() -> plugin.apply("caller")));
        assertEquals(expected, plugin.apply("caller"));
    }

    @Test
    void 中斷與喚醒會送到真正在執行的那一條() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        event(() -> plugin.apply("remember"));
        assertEquals(true, event(() -> plugin.apply("interrupted")));
        assertEquals("中斷", event(() -> plugin.apply("interrupt-reference")));
        assertEquals("中斷", event(() -> {
            CompletableFuture.runAsync(() -> {
                while (plugin.apply("state") != Thread.State.TIMED_WAITING) {
                    Thread.onSpinWait();
                }
                plugin.apply("interrupt-main");
            });
            return plugin.apply("sleep");
        }));
        assertTrue(this.server.isAlive());
        // 等待中被喚醒
        final long woken = (Long)event(() -> {
            CompletableFuture.runAsync(() -> {
                while (plugin.apply("state") != Thread.State.TIMED_WAITING) {
                    Thread.onSpinWait();
                }
                plugin.apply("unpark");
            });
            return plugin.apply("park");
        });
        assertTrue(woken < 10_000L, woken + " ms");
        // 還沒有人在執行外掛時先喚醒，下一次等待立刻回來，而且只有一次
        plugin.apply("unpark");
        final long early = (Long)event(() -> plugin.apply("park"));
        assertTrue(early < 10_000L, early + " ms");
    }

    @Test
    void 別的執行緒看得到主執行緒正在做什麼() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        event(() -> plugin.apply("remember"));
        final StackTraceElement[] trace = event(() -> CompletableFuture.supplyAsync(() -> (StackTraceElement[])plugin.apply("trace")).get());
        assertTrue(List.of(trace).stream().anyMatch(e -> e.getClassName().startsWith(MainThreadTest.class.getName())), List.of(trace).toString());
        assertEquals(Thread.State.TIMED_WAITING, plugin.apply("state")); // 沒有外掛在執行：主執行緒閒著
    }

    /** 測試用的服務，只有 {@link #serviceJar} 的載入器找得到實作。 */
    public interface Service {}

    public static final class Provided implements Service {}

    private URLClassLoader serviceJar() throws IOException {
        final Path file = this.dir.resolve("service.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new JarEntry("META-INF/services/" + Service.class.getName()));
            out.write(Provided.class.getName().getBytes());
            out.closeEntry();
        }
        return new URLClassLoader(new URL[] {file.toUri().toURL()}, MainThreadTest.class.getClassLoader());
    }

    @Test
    void 換掉類別載入器之後找得到服務() throws Exception {
        final Class<?> type = new Loader(this.meta).loadClass(SAMPLES);
        final Method services = type.getMethod("services", Class.class, ClassLoader.class);
        try (URLClassLoader jar = this.serviceJar()) {
            assertEquals(1, event(() -> services.invoke(null, Service.class, jar)));
            assertEquals(0, event(() -> services.invoke(null, Service.class, MainThreadTest.class.getClassLoader())));
        }
    }

    @Test
    void 類別載入器沒有換回來時跟著主執行緒走() throws Exception {
        final Class<?> type = new Loader(this.meta).loadClass(SAMPLES);
        final Method keep = type.getMethod("keepLoader", ClassLoader.class);
        final Function<String, Object> plugin = this.plugin();
        final ClassLoader own = this.server.getContextClassLoader();
        final ClassLoader other = new Loader(this.meta);
        region(() -> {
            final ClassLoader before = Thread.currentThread().getContextClassLoader();
            final PluginCalls.Scope scope = PluginCalls.begin("threads", false);
            keep.invoke(null, other);
            assertSame(other, Thread.currentThread().getContextClassLoader());
            PluginCalls.exit(scope);
            assertSame(before, Thread.currentThread().getContextClassLoader()); // 核心用自己的
            return null;
        }).get();
        assertSame(other, event(() -> plugin.apply("loader")));
        assertSame(own, CompletableFuture.supplyAsync(() -> ((Thread)plugin.apply("current")).getContextClassLoader() == other ? null : own).get());
        event(() -> keep.invoke(null, own));
        assertSame(own, event(() -> plugin.apply("loader")));
    }

    @Test
    void 主執行緒共用同一份ThreadLocal() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        event(() -> plugin.apply("store"));
        final List<Object> stored = List.of("建立", "參照", "[清單]", 1, "繼承");
        assertEquals(stored, event(() -> plugin.apply("locals")));
        // 其他執行緒各自一份
        final List<Object> empty = List.of("null", "null", "[]", 1, "null");
        assertEquals(empty, plugin.apply("locals"));
        assertEquals(empty, region(() -> plugin.apply("locals")).get());
        assertEquals(List.of("建立", "參照", "[清單]", 2, "繼承"), event(() -> plugin.apply("locals")));
        event(() -> plugin.apply("remove"));
        assertEquals(empty, event(() -> plugin.apply("locals")));
    }

    @Test
    void 新執行緒仍然繼承得到() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        assertEquals(List.of("繼承", "null"), event(() -> {
            plugin.apply("store");
            return plugin.apply("child");
        }));
        assertEquals(List.of("繼承", "null"), event(() -> {
            plugin.apply("locals");
            return plugin.apply("child");
        }));
    }

    @Test
    @SuppressWarnings("unchecked")
    void 外掛自己載入的函式庫看到同一條主執行緒() throws Exception {
        final String library = SAMPLES + "$Library";
        final Path file = this.dir.resolve("library.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            out.putNextEntry(new JarEntry(library.replace('.', '/') + ".class"));
            out.write(bytes(library));
            out.closeEntry();
        }
        final URL[] urls = {file.toUri().toURL()};
        final Class<?> loaders = new Loader(this.meta).loadClass(SAMPLES + "$Libraries");
        for (final URLClassLoader loader : List.of((URLClassLoader)loaders.getConstructor(URL[].class).newInstance((Object)urls),
            (URLClassLoader)loaders.getMethod("direct", URL[].class).invoke(null, (Object)urls),
            (URLClassLoader)loaders.getMethod("factory", URL[].class).invoke(null, (Object)urls),
            PaperView.librariesFor(this.meta, urls, ClassLoader.getPlatformClassLoader()))) {
            try (loader) {
                final Class<?> type = loader.loadClass(library);
                assertSame(loader, type.getClassLoader());
                assertNotNull(type.getPackage());
                assertNotNull(type.getProtectionDomain().getCodeSource().getLocation());
                final Supplier<Thread> seen = (Supplier<Thread>)type.getConstructor().newInstance();
                assertSame(this.server, event(seen::get), loader.toString());
                assertSame(Thread.currentThread(), seen.get());
            }
        }
        this.configure(false);
        assertSame(URLClassLoader.class, PaperView.librariesFor(this.meta, urls, null).getClass());
    }

    /** 拿著鎖觸發事件的外掛，和在事件裡等同一把鎖的外掛：權杖會暫時借出去，兩邊不可以同時當主執行緒。 */
    @Test
    void 互相卡在鎖上時不會同時存取() throws Exception {
        final Function<String, Object> plugin = this.plugin();
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch locked = new CountDownLatch(1);
        final CountDownLatch inEvent = new CountDownLatch(1);
        final boolean[] running = new boolean[1];
        final CompletableFuture<Object> waiting = region(() -> {
            locked.await();
            final PluginCalls.Scope scope = PluginCalls.begin("waiting", false);
            try {
                inEvent.countDown();
                lock.lock(); // 對方拿著鎖等權杖，只能先讓它做
                lock.unlock();
                final Object seen = plugin.apply("locals");
                return List.of(seen, running[0]);
            } finally {
                PluginCalls.exit(scope);
            }
        });
        final CompletableFuture<Object> holding = region(() -> {
            lock.lock();
            locked.countDown();
            inEvent.await();
            final PluginCalls.Scope scope = PluginCalls.begin("holding", false);
            try {
                running[0] = true;
                lock.unlock(); // 對方從這裡開始可以往下走
                Thread.sleep(300L);
                plugin.apply("store");
                running[0] = false;
                return null;
            } finally {
                PluginCalls.exit(scope);
            }
        });
        assertNull(holding.get(30L, TimeUnit.SECONDS));
        assertEquals(List.of(List.of("建立", "參照", "[清單]", 1, "繼承"), false), waiting.get(30L, TimeUnit.SECONDS));
        assertFalse(PluginCalls.GATE.hasToken());
    }
}
