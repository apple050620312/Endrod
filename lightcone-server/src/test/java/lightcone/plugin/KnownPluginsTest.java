package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 已知直接執行會少做事的外掛，預設排隊；使用者的設定優先。 */
class KnownPluginsTest {

    private static final String[] FLAGS = {"active", "commandsOnly", "sealed"};

    @TempDir
    Path dir;
    private boolean[] before;
    private Set<String> queued;
    private Set<String> queuedBefore;

    private static Field field(final Class<?> type, final String name) throws Exception {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void start() throws Exception {
        this.before = new boolean[FLAGS.length];
        for (int i = 0; i < FLAGS.length; i++) {
            final Field flag = field(PluginTiers.class, FLAGS[i]);
            this.before[i] = flag.getBoolean(null);
            flag.setBoolean(null, false);
        }
        this.queued = (Set<String>)field(PluginTiers.class, "QUEUED").get(null);
        this.queuedBefore = Set.copyOf(this.queued);
        this.queued.clear();
        this.configure("");
    }

    @AfterEach
    void stop() throws Exception {
        for (int i = 0; i < FLAGS.length; i++) {
            field(PluginTiers.class, FLAGS[i]).setBoolean(null, this.before[i]);
        }
        this.queued.clear();
        this.queued.addAll(this.queuedBefore);
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private void configure(final String plugins) throws Exception {
        final Path file = Files.createTempFile(this.dir, "config", ".yml");
        Files.writeString(file, plugins.isEmpty() ? "" : "plugins:\n  " + plugins + "\n");
        LightConeConfig.load(file);
    }

    private static boolean admit(final String name, final boolean supported) throws Exception {
        final PluginDescriptionFile meta = new PluginDescriptionFile(new StringReader(
            "name: " + name + "\nversion: '1'\nmain: x.Main\nfolia-supported: " + supported + "\n"));
        assertTrue(PluginTiers.admit(meta));
        return PluginTiers.isQueued(meta);
    }

    @Test
    void 名單上的外掛標示支援也排隊() throws Exception {
        assertTrue(admit("MythicMobs", true));
        assertEquals(false, admit("SomethingElse", true));
        assertTrue(admit("Ordinary", false));
    }

    @Test
    void 使用者寫在native的優先() throws Exception {
        this.configure("native: [mythicmobs]");
        assertEquals(false, admit("MythicMobs", true));
    }

    @Test
    void 同時寫在queued與native時仍然排隊() throws Exception {
        this.configure("native: [MythicMobs]\n  queued: [MythicMobs]");
        assertTrue(admit("MythicMobs", true));
    }

    @Test
    void 關閉時照外掛的標示() throws Exception {
        this.configure("queue-known: false");
        assertEquals(false, admit("MythicMobs", true));
        assertTrue(admit("MythicMobs", false));
    }

    @Test
    void 協調器沒有啟用時執行中載入的照標示直接執行() throws Exception {
        PluginTiers.seal();
        assertEquals(false, admit("MythicMobs", true));
        assertThrows(IllegalStateException.class, () -> admit("Ordinary", false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void 名單的寫法正確() throws Exception {
        final Map<String, String> missing = (Map<String, String>)field(KnownPlugins.class, "MISSING").get(null);
        missing.forEach((name, reason) -> {
            assertEquals(name.toLowerCase(java.util.Locale.ROOT), name);
            assertTrue(!reason.isBlank() && !reason.endsWith("。"), name);
        });
    }
}
