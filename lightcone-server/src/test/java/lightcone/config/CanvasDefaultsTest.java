package lightcone.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 預設值是 auto 的項目：從 CanvasMC 換過來的伺服器照它的做法，其他伺服器是 true。 */
class CanvasDefaultsTest {

    private static final String CANVAS = "server-mod-name: x\n";

    /** 不能分世界設定的項目。 */
    private static final List<String> KEYS = List.of("regions.compact", "plugins.queue-known", "plugins.default-permissions",
        "events.native-plugins", "travel.keep-open-screens", "travel.paper-respawn", "commands.command-blocks", "commands.functions",
        "plugins.legacy-scheduler", "commands.wait-for-targets", "events.check-unheard", "worlds.stop-to-create");

    /** 可以分世界設定的項目。 */
    private static final List<String> WORLD_KEYS = List.of("special-mobs-per-world", "vanilla-respawn-search", "mob-cap-whole-world", "mob-despawn-whole-world");

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private static List<Boolean> values() {
        final LightConeConfig config = LightConeConfig.get();
        return List.of(config.regions.compact(), config.plugins.queueKnown(), config.plugins.defaultPermissions(),
            config.events.nativePlugins(), config.travel.keepScreens(), config.travel.paperRespawn(), config.commands.commandBlocks(), config.commands.functions(),
            config.plugins.legacyScheduler(), config.commands.waitForTargets(), config.events.checkUnheard(), config.worlds.stopToCreate());
    }

    private static List<Boolean> worldValues(final String... names) {
        final WorldSettings world = LightConeConfig.get().world(names);
        return List.of(world.specialMobsPerWorld, world.vanillaRespawnSearch, world.mobCapWholeWorld, world.despawnWholeWorld);
    }

    private static boolean respawnSearch(final String... names) {
        return LightConeConfig.get().world(names).vanillaRespawnSearch;
    }

    /** @param canvas CanvasMC 設定檔的內容；沒有那個檔案時是 {@code null} */
    private Path load(final String canvas, final String own) throws IOException {
        final Path folder = Files.createTempDirectory(this.dir, "server");
        final Path file = Files.writeString(folder.resolve("lightcone.yml"), own);
        if (canvas != null) {
            Files.writeString(folder.resolve("canvas-server.yml"), canvas);
        }
        LightConeConfig.load(file);
        return file;
    }

    private static String choose(final String value) {
        final StringBuilder yaml = new StringBuilder();
        for (final String section : KEYS.stream().map(key -> key.substring(0, key.indexOf('.'))).distinct().toList()) {
            yaml.append(section).append(":\n");
            KEYS.stream().filter(key -> key.startsWith(section + ".")).forEach(key -> yaml.append("  ").append(key.substring(section.length() + 1)).append(": ").append(value).append('\n'));
        }
        return yaml.toString();
    }

    @Test
    void 從CanvasMC換過來時照它的做法() throws IOException {
        this.load(CANVAS, "");
        assertTrue(LightConeConfig.get().compat.likeCanvas());
        assertEquals(KEYS.stream().map(key -> false).toList(), values());
        assertFalse(respawnSearch("minecraft:overworld", "world"));
    }

    /** 區域大小和 CanvasMC 相同時，它會丟出例外的地方這裡也丟。縮小之後，原本屬於同一個區域的兩處可能分開，外掛直接讀寫另一邊仍要成功。 */
    @Test
    void 從CanvasMC換過來時縮小區域才借用() throws IOException {
        assertFalse(this.borrows(CANVAS, ""));
        assertTrue(this.borrows(CANVAS, "regions:\n  compact: true\n"));
        assertFalse(this.borrows(CANVAS, "regions:\n  compact: true\nplugins:\n  borrow-regions: false\n"));
        assertTrue(this.borrows(CANVAS, "plugins:\n  borrow-regions: true\n"));
        assertTrue(this.borrows(CANVAS, "compat:\n  canvas-config: false\n"));
    }

    @Test
    void 其他伺服器一律借用區域() throws IOException {
        assertTrue(this.borrows(null, ""));
        assertTrue(this.borrows(null, "regions:\n  compact: false\n"));
        assertFalse(this.borrows(null, "plugins:\n  borrow-regions: false\n"));
        assertThrows(IllegalStateException.class, () -> this.borrows(CANVAS, "plugins:\n  borrow-regions: maybe\n"));
    }

    private boolean borrows(final String canvas, final String own) throws IOException {
        this.load(canvas, own);
        return LightConeConfig.get().plugins.borrowRegions();
    }

    @Test
    void 其他伺服器是原版或Paper的做法() throws IOException {
        this.load(null, "");
        assertFalse(LightConeConfig.get().compat.likeCanvas());
        assertEquals(KEYS.stream().map(key -> true).toList(), values());
        assertTrue(respawnSearch("minecraft:overworld", "world"));
    }

    @Test
    void 不沿用CanvasMC的設定時也不照它的做法() throws IOException {
        this.load(CANVAS, "compat:\n  canvas-config: false\n");
        assertFalse(LightConeConfig.get().compat.likeCanvas());
        assertEquals(KEYS.stream().map(key -> true).toList(), values());
        assertTrue(respawnSearch("minecraft:overworld", "world"));
    }

    @Test
    void 自己選的優先() throws IOException {
        this.load(CANVAS, choose("true"));
        assertEquals(KEYS.stream().map(key -> true).toList(), values());
        this.load(null, choose("false"));
        assertEquals(KEYS.stream().map(key -> false).toList(), values());
        assertFalse(LightConeConfig.get().compat.likeCanvas()); // 關掉是照 Folia，不是照 CanvasMC
    }

    @Test
    void 每一項各自生效() throws IOException {
        for (int i = 0; i < KEYS.size(); i++) {
            final String[] key = KEYS.get(i).split("\\.");
            this.load(CANVAS, key[0] + ":\n  " + key[1] + ": true\n");
            final int chosen = i;
            assertEquals(Stream.iterate(0, n -> n + 1).limit(KEYS.size()).map(n -> n == chosen).toList(), values(), KEYS.get(i));
        }
    }

    @Test
    void 分世界的項目也照它的做法() throws IOException {
        this.load(CANVAS, "");
        assertEquals(WORLD_KEYS.stream().map(key -> false).toList(), worldValues("minecraft:overworld", "world"));
        this.load(null, "");
        assertEquals(WORLD_KEYS.stream().map(key -> true).toList(), worldValues("minecraft:overworld", "world"));
        for (int i = 0; i < WORLD_KEYS.size(); i++) {
            this.load(CANVAS, "world-settings:\n  world_nether:\n    " + WORLD_KEYS.get(i) + ": true\n");
            final int chosen = i;
            assertEquals(Stream.iterate(0, n -> n + 1).limit(WORLD_KEYS.size()).map(n -> n == chosen).toList(), worldValues("minecraft:the_nether", "world_nether"), WORLD_KEYS.get(i));
            assertEquals(WORLD_KEYS.stream().map(key -> false).toList(), worldValues("minecraft:overworld", "world"));
        }
    }

    @Test
    void 每個世界可以分開選() throws IOException {
        this.load(CANVAS, "world-settings:\n  minecraft:the_nether:\n    vanilla-respawn-search: true\n");
        assertFalse(respawnSearch("minecraft:overworld", "world"));
        assertTrue(respawnSearch("minecraft:the_nether", "world_nether"));

        this.load(CANVAS, "world-settings:\n  default:\n    vanilla-respawn-search: true\n  minecraft:the_nether:\n    vanilla-respawn-search: auto\n");
        assertTrue(respawnSearch("minecraft:overworld", "world"));
        assertFalse(respawnSearch("minecraft:the_nether", "world_nether"));

        this.load(null, "world-settings:\n  default:\n    vanilla-respawn-search: false\n  minecraft:the_nether:\n    vanilla-respawn-search: auto\n");
        assertFalse(respawnSearch("minecraft:overworld", "world"));
        assertTrue(respawnSearch("minecraft:the_nether", "world_nether"));
    }

    @Test
    void 寫錯時停止啟動() {
        for (final String key : KEYS) {
            final String[] path = key.split("\\.");
            assertThrows(IllegalStateException.class, () -> this.load(CANVAS, path[0] + ":\n  " + path[1] + ": maybe\n"), key);
        }
        assertThrows(IllegalStateException.class, () -> this.load(CANVAS, "world-settings:\n  default:\n    vanilla-respawn-search: maybe\n"));
        assertThrows(IllegalStateException.class, () -> this.load(CANVAS, "world-settings:\n  minecraft:the_end:\n    vanilla-respawn-search: 1\n"));
        assertThrows(IllegalStateException.class, () -> this.load(CANVAS, "world-settings:\n  minecraft:the_end:\n    locator-bar: auto\n"));
        assertThrows(IllegalStateException.class, () -> this.load(CANVAS, "world-settings:\n  default:\n    locator-bar: auto\n"));
    }

    @Test
    void 檔案裡寫的是auto() throws IOException {
        for (final String canvas : new String[] {CANVAS, null}) {
            final Path file = this.load(canvas, "");
            final String written = Files.readString(file);
            for (final String key : KEYS) {
                assertTrue(written.contains("\n  " + key.substring(key.indexOf('.') + 1) + ": auto\n"), key);
            }
            assertTrue(written.contains("\n    vanilla-respawn-search: auto\n"));
            LightConeConfig.load(file);
            assertEquals(written, Files.readString(file));
        }
    }
}
