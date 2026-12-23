package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.util.Set;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 外掛指定用伺服器的類別載入器查類別。 */
class PaperViewRewriteTest {

    private static final class Loader extends ClassLoader {

        Loader(final ClassLoader parent) {
            super(parent);
        }

        Class<?> define(final byte[] bytes) {
            return this.defineClass(null, bytes, 0, bytes.length);
        }
    }

    private PluginDescriptionFile meta;

    @BeforeEach
    void start() throws Exception {
        this.meta = new PluginDescriptionFile(new StringReader("name: rewritten\nversion: '1'\nmain: detect.Main\n"));
        assertTrue(PluginTiers.admit(this.meta));
    }

    @AfterEach
    void stop() throws Exception {
        final Field queued = PluginTiers.class.getDeclaredField("QUEUED");
        queued.setAccessible(true);
        ((Set<?>) queued.get(null)).clear();
        final Field active = PluginTiers.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(null, false);
    }

    @Test
    void explicitServerLoaderAnswersLikePaper() throws Exception {
        final byte[] original = PluginEnvironmentTest.renamed(PluginEnvironmentTest.Lib.class, "detect/Lib");
        final Class<?> plain = new Loader(PaperView.class.getClassLoader()).define(original);
        final Class<?> rewritten = new Loader(PaperView.parentFor(this.meta, PaperView.class.getClassLoader())).define(PaperView.rewrite(this.meta, original));
        for (final String method : new String[] {"foundInServer", "loadedByServer"}) {
            assertTrue(ask(plain, method, PluginEnvironmentTest.FOLIA), method);
            assertFalse(ask(rewritten, method, PluginEnvironmentTest.FOLIA), method);
            assertTrue(ask(rewritten, method, "io.papermc.paper.threadedregions.TickRegions"), method);
            assertTrue(ask(rewritten, method, "net.minecraft.server.MinecraftServer"), method);
            assertFalse(ask(rewritten, method, "not.existing.Type"), method);
        }
    }

    @Test
    void leavesOtherClassesAlone() throws Exception {
        final byte[] unrelated = PluginEnvironmentTest.renamed(PluginEnvironmentTest.Main.class, "detect/Main");
        assertSame(unrelated, PaperView.rewrite(this.meta, unrelated));
        final byte[] original = PluginEnvironmentTest.renamed(PluginEnvironmentTest.Lib.class, "detect/Lib");
        assertSame(original, PaperView.rewrite(new PluginDescriptionFile("other", "1", "detect.Main"), original));
    }

    private static boolean ask(final Class<?> type, final String method, final String name) throws Exception {
        return (boolean) type.getMethod(method, String.class).invoke(null, name);
    }
}
