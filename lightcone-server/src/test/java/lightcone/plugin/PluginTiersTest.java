package lightcone.plugin;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 登記的狀態是靜態的，也不能復原，所以每個測試各載入一份 {@link PluginTiers}。 */
class PluginTiersTest {

    private Class<?> tiers;

    @BeforeEach
    void load() throws ClassNotFoundException {
        final ClassLoader parent = PluginTiers.class.getClassLoader();
        this.tiers = Class.forName(PluginTiers.class.getName(), true, new ClassLoader(parent) {
            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith(PluginTiers.class.getName())) {
                    return super.loadClass(name, resolve);
                }
                synchronized (this.getClassLoadingLock(name)) {
                    final Class<?> loaded = this.findLoadedClass(name);
                    if (loaded != null) {
                        return loaded;
                    }
                    try (InputStream in = parent.getResourceAsStream(name.replace('.', '/') + ".class")) {
                        final byte[] code = in.readAllBytes();
                        return this.defineClass(name, code, 0, code.length);
                    } catch (final IOException ex) {
                        throw new ClassNotFoundException(name, ex);
                    }
                }
            }
        });
    }

    private Object call(final String method, final Object... args) throws Throwable {
        try {
            return args.length == 0 ? this.tiers.getMethod(method).invoke(null)
                : this.tiers.getMethod(method, PluginMeta.class).invoke(null, args);
        } catch (final InvocationTargetException ex) {
            throw ex.getCause();
        }
    }

    private static PluginMeta plugin(final String name) {
        return new PluginDescriptionFile(name, "1", "example.Main");
    }

    @Test
    void 協調器已經啟用時執行中可以載入一般外掛() throws Throwable {
        this.call("admit", plugin("AtStartup"));
        this.call("seal");
        assertEquals(true, this.call("admit", plugin("Late")));
        assertEquals(true, this.call("isQueued", plugin("Late")));
        assertEquals(false, this.call("isQueued", plugin("Other")));
    }

    @Test
    void 協調器沒有啟用時執行中不可以載入一般外掛() throws Throwable {
        this.call("seal");
        assertInstanceOf(IllegalStateException.class, assertThrows(Throwable.class, () -> this.call("admit", plugin("Late"))));
        assertEquals(false, this.call("isActive"));
    }
}
