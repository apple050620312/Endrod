package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.destroystokyo.paper.utils.PaperPluginLogger;
import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import io.papermc.paper.plugin.loader.PaperClasspathBuilder;
import io.papermc.paper.plugin.loader.library.impl.JarLibrary;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import io.papermc.paper.plugin.provider.type.spigot.SpigotPluginProvider;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.logging.Logger;
import lightcone.config.LightConeConfig;
import net.kyori.adventure.key.Key;
import net.minecraft.SharedConstants;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;

/** 外掛用類別名稱與伺服器名稱判斷底層時得到的答案。用真正的外掛載入器，外掛與函式庫都打包成 jar。 */
class PluginEnvironmentTest {

    static final String FOLIA = "io.papermc.paper.threadedregions.RegionizedServer";

    /** 打包時改名成 detect.Lib，讓它只能從函式庫的 jar 載入。 */
    public static final class Lib {

        public static boolean found(final String name) {
            try {
                Class.forName(name, false, Lib.class.getClassLoader());
                return true;
            } catch (final ClassNotFoundException e) {
                return false;
            }
        }

        /** 最常見的寫法。 */
        public static boolean plain(final String name) {
            try {
                Class.forName(name);
                return true;
            } catch (final ClassNotFoundException e) {
                return false;
            } catch (final LinkageError | RuntimeException e) {
                return true; // 找得到，只是測試裡不能初始化
            }
        }

        public static boolean resource(final String name) {
            return Lib.class.getClassLoader().getResource(name.replace('.', '/') + ".class") != null;
        }

        public static boolean foundInServer(final String name) {
            try {
                Class.forName(name, false, Bukkit.class.getClassLoader());
                return true;
            } catch (final ClassNotFoundException e) {
                return false;
            }
        }

        public static boolean loadedByServer(final String name) {
            try {
                Bukkit.class.getClassLoader().loadClass(name);
                return true;
            } catch (final ClassNotFoundException e) {
                return false;
            }
        }

        public static boolean folia() {
            return ServerBuildInfo.buildInfo().isBrandCompatible(Key.key("papermc", "folia"));
        }

        public static String brand() {
            return ServerBuildInfo.buildInfo().brandId().asString() + " " + ServerBuildInfo.buildInfo().brandName();
        }
    }

    /** 打包時改名成 detect.Main。 */
    public static final class Main extends JavaPlugin {

        public Main() {
            Thread.currentThread().setContextClassLoader(this.getClass().getClassLoader());
        }
    }

    @TempDir
    Path dir;
    private final List<AutoCloseable> open = new ArrayList<>();
    /** 之後載入的外掛相依先前載入的每一個。 */
    private boolean depends;

    @BeforeEach
    void start() throws Exception {
        SharedConstants.tryDetectVersion();
        final Path file = this.dir.resolve("lightcone.yml");
        Files.writeString(file, "plugins:\n  allow-unsupported: true\n  queued: [forced]\n  native: [trusted]\n");
        LightConeConfig.load(file);
        final UnsafeValues unsafe = proxy(UnsafeValues.class, Map.of("processClass", 2));
        final Server server = proxy(Server.class, Map.of("getUnsafe", unsafe, "getPluginsFolder", this.dir.toFile(), "getLogger", Logger.getLogger("test")));
        field(Bukkit.class, "server").set(null, server);
    }

    @AfterEach
    void stop() throws Exception {
        for (final AutoCloseable closeable : this.open) {
            closeable.close();
        }
        field(Bukkit.class, "server").set(null, null);
        ((java.util.Set<?>) field(PluginTiers.class, "QUEUED").get(null)).clear();
        field(PluginTiers.class, "active").setBoolean(null, false);
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void ordinaryPluginCannotSeeFolia() throws Exception {
        final Class<?> lib = this.bukkitPlugin("ordinary", false, false);
        assertFalse(found(lib, FOLIA));
        assertFalse(found(lib, "io.papermc.paper.threadedregions.TickRegions$TickRegionData"));
        assertFalse(found(lib, "io.papermc.paper.threadedregions.scheduler.FoliaRegionScheduler"));
        assertFalse((boolean) lib.getMethod("resource", String.class).invoke(null, FOLIA));
        assertFalse((boolean) lib.getMethod("folia").invoke(null));
        assertEquals("papermc:paper Paper", lib.getMethod("brand").invoke(null));
        assertSeesPaper(lib);
    }

    @Test
    void libraryOfOrdinaryPluginCannotSeeFolia() throws Exception {
        for (final Class<?> lib : List.of(this.bukkitPlugin("ordinary", false, true), this.paperPlugin("modern", false, true))) {
            assertFalse(lib.getClassLoader() instanceof ConfiguredPluginClassLoader);
            assertFalse(found(lib, FOLIA));
            assertFalse((boolean) lib.getMethod("resource", String.class).invoke(null, FOLIA));
            assertFalse((boolean) lib.getMethod("folia").invoke(null));
            assertSeesPaper(lib);
        }
    }

    @Test
    void ordinaryPaperPluginCannotSeeFolia() throws Exception {
        final Class<?> lib = this.paperPlugin("modern", false, false);
        assertFalse(found(lib, FOLIA));
        assertFalse((boolean) lib.getMethod("resource", String.class).invoke(null, FOLIA));
        assertSeesPaper(lib);
    }

    /** 自己找不到的類別會再問相依的外掛，標示支援的外掛可以從伺服器查到。 */
    @Test
    void ordinaryPluginCannotSeeFoliaThroughDependencies() throws Exception {
        this.depends = true;
        this.bukkitPlugin("aware", true, false);
        this.assertDependentsCannotSeeFolia("a");
        this.bukkitPlugin("awareWithLibrary", true, true);
        this.assertDependentsCannotSeeFolia("b");
        final Class<?> aware = this.paperPlugin("awarePaper", true, false);
        this.assertDependentsCannotSeeFolia("c");
        assertTrue(found(aware, FOLIA));
        assertTrue((boolean) aware.getMethod("plain", String.class).invoke(null, "io.papermc.paper.threadedregions.RegionizedWorldData"));
    }

    private void assertDependentsCannotSeeFolia(final String prefix) throws Exception {
        for (final Class<?> lib : List.of(this.bukkitPlugin(prefix + "1", false, false), this.bukkitPlugin(prefix + "2", false, true),
            this.paperPlugin(prefix + "3", false, false), this.paperPlugin(prefix + "4", false, true))) {
            assertFalse(found(lib, FOLIA), prefix);
            assertFalse((boolean) lib.getMethod("plain", String.class).invoke(null, "io.papermc.paper.threadedregions.RegionizedWorldData"), prefix);
            assertSeesPaper(lib);
        }
    }

    @Test
    void supportedPluginSeesFolia() throws Exception {
        for (final Class<?> lib : List.of(this.bukkitPlugin("aware", true, false), this.bukkitPlugin("aware2", true, true),
            this.paperPlugin("aware3", true, false), this.paperPlugin("aware4", true, true), this.bukkitPlugin("trusted", false, false))) {
            assertTrue(found(lib, FOLIA));
            // 沒有函式庫的 Bukkit 外掛只會找外掛裡的資源，其他的會問到伺服器
            assertEquals(!lib.getClassLoader().getClass().getSimpleName().equals("PluginClassLoader"),
                lib.getMethod("resource", String.class).invoke(null, FOLIA));
            assertTrue((boolean) lib.getMethod("folia").invoke(null));
            assertNotEquals("papermc:paper Paper", lib.getMethod("brand").invoke(null));
            assertSeesPaper(lib);
        }
    }

    /** 管理員要求排隊的外掛即使標示支援，也改用 Paper 的排程方式。 */
    @Test
    void forcedQueuedPluginCannotSeeFolia() throws Exception {
        assertFalse(found(this.bukkitPlugin("forced", true, false), FOLIA));
    }

    private static void assertSeesPaper(final Class<?> lib) throws Exception {
        for (final String name : new String[] {"EntityScheduler", "TickRegions", "RegionizedServerInitEvent", "scheduler.ScheduledTask",
            "scheduler.FoliaGlobalRegionScheduler", "scheduler.ScheduledTask$ExecutionState"}) {
            assertTrue(found(lib, "io.papermc.paper.threadedregions." + name), name);
        }
        assertTrue(found(lib, "net.minecraft.server.MinecraftServer"));
        assertTrue(found(lib, "org.bukkit.Bukkit"));
    }

    static boolean found(final Class<?> lib, final String name) throws Exception {
        return (boolean) lib.getMethod("found", String.class).invoke(null, name);
    }

    /** @return 由外掛（或它的函式庫）載入的 detect.Lib */
    private Class<?> bukkitPlugin(final String name, final boolean supported, final boolean library) throws Exception {
        final Path libraryJar = this.jar(name + "-lib", Map.of("detect/Lib", Lib.class));
        final Path jar = this.jar(name, library ? Map.of("detect/Main", Main.class) : Map.of("detect/Main", Main.class, "detect/Lib", Lib.class));
        final PluginDescriptionFile meta = new PluginDescriptionFile(new StringReader(
            "name: " + name + "\nversion: '1'\nmain: detect.Main\napi-version: '1.21'\nfolia-supported: " + supported + "\n"));
        final JarFile file = this.keep(new JarFile(jar.toFile()));
        final SpigotPluginProvider provider = SpigotPluginProvider.FACTORY.build(file, meta, jar);
        if (library) {
            field(SpigotPluginProvider.class, "paperLibraryPaths").set(provider, List.of(libraryJar));
        }
        provider.setContext(proxy(io.papermc.paper.plugin.provider.entrypoint.DependencyContext.class, this.depends ? Map.of("isTransitiveDependency", true) : Map.of()));
        final Thread thread = Thread.currentThread();
        final ClassLoader before = thread.getContextClassLoader();
        final ClassLoader loader;
        try {
            provider.createInstance();
        } catch (final ClassCastException e) {
            // 外掛已經建立，接著要向真正的伺服器登記；測試裡沒有伺服器
        } finally {
            loader = thread.getContextClassLoader();
            thread.setContextClassLoader(before);
        }
        assertNotSame(before, loader);
        return this.lib(loader);
    }

    private Class<?> paperPlugin(final String name, final boolean supported, final boolean library) throws Exception {
        final Path libraryJar = this.jar(name + "-lib", Map.of("detect/Lib", Lib.class));
        final Path jar = this.jar(name, library ? Map.of("detect/Main", Main.class) : Map.of("detect/Main", Main.class, "detect/Lib", Lib.class));
        final PaperPluginMeta meta = PaperPluginMeta.create(new BufferedReader(new StringReader(
            "name: " + name + "\nversion: '1'\nmain: detect.Main\napi-version: '1.21'\nfolia-supported: " + supported + "\n")));
        assertTrue(PluginTiers.admit(meta));
        final PaperClasspathBuilder builder = new PaperClasspathBuilder(null);
        if (library) {
            builder.addLibrary(new JarLibrary(libraryJar));
        }
        final PaperPluginClassLoader loader = builder.buildClassLoader(PaperPluginLogger.getLogger(meta), jar, this.keep(new JarFile(jar.toFile())), meta);
        loader.refreshClassloaderDependencyTree(proxy(io.papermc.paper.plugin.provider.entrypoint.DependencyContext.class, this.depends ? Map.of("isTransitiveDependency", true) : Map.of()));
        return this.lib(loader);
    }

    private Class<?> lib(final ClassLoader loader) throws ClassNotFoundException {
        final Class<?> lib = Class.forName("detect.Lib", true, loader);
        this.keep((AutoCloseable) loader);
        this.keep((AutoCloseable) lib.getClassLoader());
        this.keep(() -> PaperClassLoaderStorage.instance().unregisterClassloader((ConfiguredPluginClassLoader) loader));
        return lib;
    }

    private <T extends AutoCloseable> T keep(final T closeable) {
        this.open.addFirst(closeable);
        return closeable;
    }

    private Path jar(final String name, final Map<String, Class<?>> classes) throws IOException {
        final Path file = this.dir.resolve(name + ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(file))) {
            for (final Map.Entry<String, Class<?>> entry : classes.entrySet()) {
                out.putNextEntry(new JarEntry(entry.getKey() + ".class"));
                out.write(renamed(entry.getValue(), entry.getKey()));
                out.closeEntry();
            }
        }
        return file;
    }

    static byte[] renamed(final Class<?> type, final String name) throws IOException {
        final String old = type.getName().replace('.', '/');
        final URL url = type.getClassLoader().getResource(old + ".class");
        assertNotNull(url);
        try (InputStream in = url.openStream()) {
            final ClassReader reader = new ClassReader(in.readAllBytes());
            final ClassWriter writer = new ClassWriter(0);
            reader.accept(new ClassRemapper(writer, new SimpleRemapper(old, name)), 0);
            return writer.toByteArray();
        }
    }

    private static Field field(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** 只回答列出的方法；值是 2 的整數代表回傳第三個參數。 */
    @SuppressWarnings("unchecked")
    private static <T> T proxy(final Class<T> type, final Map<String, Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            final Object answer = answers.get(method.getName());
            if (answer instanceof Integer index) {
                return args[index];
            }
            return answer == null && method.getReturnType() == boolean.class ? Boolean.FALSE : answer;
        });
    }
}
