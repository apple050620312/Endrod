package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import lightcone.config.LightConeConfig;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Supplier;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 標示支援的外掛在錯誤的執行緒存取世界時，只建議一次。 */
class SuggestQueuedTest {

    @TempDir
    Path dir;

    /** 由外掛的類別載入器載入，模擬外掛呼叫核心。 */
    public static final class Caller implements Supplier<String> {
        @Override
        public String get() {
            return PluginTiers.suggestQueued();
        }
    }

    private abstract static class Loader extends ClassLoader implements ConfiguredPluginClassLoader {
        Loader(final ClassLoader parent) {
            super(parent);
        }
    }

    private static Supplier<String> plugin(final PluginDescriptionFile meta) throws Exception {
        final String name = Caller.class.getName();
        final ClassLoader loader = new Loader(SuggestQueuedTest.class.getClassLoader()) {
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

    private void configure(final boolean suggest) throws Exception {
        final Path file = this.dir.resolve(suggest + ".yml");
        Files.writeString(file, "plugins:\n  suggest-queued: " + suggest + "\n");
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
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void 每個外掛只說明一次() throws Exception {
        final Supplier<String> first = plugin(new PluginDescriptionFile("Native", "1", "x.Main"));
        assertEquals("Native", first.get());
        assertNull(first.get());
        assertEquals("Another", plugin(new PluginDescriptionFile("Another", "1", "x.Main")).get());
    }

    @Test
    void 伺服器自己與排隊的外掛不說明() throws Exception {
        assertNull(PluginTiers.suggestQueued());
        final PluginDescriptionFile meta = new PluginDescriptionFile(new StringReader("name: Ordinary\nversion: '1'\nmain: x.Main\n"));
        PluginTiers.admit(meta);
        assertNull(plugin(meta).get());
    }

    @Test
    void 可以關閉() throws Exception {
        this.configure(false);
        assertNull(plugin(new PluginDescriptionFile("Native", "1", "x.Main")).get());
    }
}
