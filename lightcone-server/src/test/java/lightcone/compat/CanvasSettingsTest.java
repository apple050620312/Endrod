package lightcone.compat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import lightcone.config.LightConeConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CanvasSettingsTest {

    private static final String KEY = "tile-entity-snapshot-creation: ";
    private static final FileTime OLD = FileTime.fromMillis(1_000_000_000_000L);

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() throws IOException {
        Files.deleteIfExists(this.canvas());
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void givesSnapshotsLikePaperWithoutCanvasFile() throws IOException {
        assertTrue(this.load());
        assertFalse(Files.exists(this.canvas()), "不可以建立 CanvasMC 的檔案");
    }

    @Test
    void followsCanvasFile() throws IOException {
        this.writeCanvas(KEY + "false\n");
        assertFalse(this.load());
        this.writeCanvas(KEY + "true\n");
        assertTrue(this.load());
    }

    @Test
    void usesCanvasDefaultWhenItsFileOmitsTheKey() throws IOException {
        this.writeCanvas("server-mod-name: Canvas\n");
        assertFalse(this.load());
    }

    /** 第一次啟動時會把缺少的項目寫進檔案，之後不可以把它當成使用者的選擇。 */
    @Test
    void keepsFollowingCanvasFileAfterWritingDefaults() throws IOException {
        assertTrue(this.load());
        assertTrue(Files.readString(this.own()).contains("block-state-snapshots: auto"));
        this.writeCanvas(KEY + "false\n");
        assertFalse(this.load());
        assertFalse(this.load());
        Files.delete(this.canvas());
        assertTrue(this.load());
    }

    @Test
    void explicitValueWins() throws IOException {
        this.writeCanvas(KEY + "false\n");
        this.load();
        Files.writeString(this.own(), Files.readString(this.own()).replace("block-state-snapshots: auto", "block-state-snapshots: true"));
        assertTrue(this.load());
        assertTrue(this.load());
        this.writeCanvas(KEY + "true\n");
        Files.writeString(this.own(), "plugins:\n  block-state-snapshots: false\n");
        assertFalse(this.load());
        Files.delete(this.canvas());
        assertFalse(this.load());
    }

    @Test
    void masterSwitchIgnoresCanvasFile() throws IOException {
        this.writeCanvas(KEY + "false\n");
        Files.writeString(this.own(), "compat:\n  canvas-config: false\n");
        assertTrue(this.load());
    }

    @Test
    void treatsDamagedFilesAsMissing() throws IOException {
        for (final String damaged : new String[] {"a: [1, 2\n" + KEY + "false\n", "just text", "\t" + KEY + "false\n", KEY + "maybe\n"}) {
            this.writeCanvas(damaged);
            assertTrue(this.load(), damaged);
        }
        Files.delete(this.canvas());
        Files.createDirectory(this.canvas());
        assertTrue(this.load());
    }

    /** 編碼不對的註解不可以讓整份檔案失效。 */
    @Test
    void readsFilesWithInvalidEncoding() throws IOException {
        final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        bytes.write(new byte[] {'#', ' ', (byte) 0xA4, (byte) 0xA4, (byte) 0xC3, (byte) 0x28, '\n'});
        bytes.write((KEY + "true\nnetworking:\n  filter-velocity-packet: true\n").getBytes(StandardCharsets.UTF_8));
        this.writeCanvas(bytes.toByteArray());
        assertTrue(this.load());
        assertTrue(LightConeConfig.get().network.filterVelocity());
    }

    @Test
    void rejectsOtherValuesInOwnFile() throws IOException {
        Files.writeString(this.own(), "plugins:\n  block-state-snapshots: sometimes\n");
        assertThrows(IllegalStateException.class, this::load);
    }

    @Test
    void networkOptionsFollowCanvas() throws IOException {
        this.assertNetwork(false, false);
        assertTrue(Files.readString(this.own()).contains("lenient-keepalive: auto"));
        assertTrue(Files.readString(this.own()).contains("filter-velocity: auto"));
        this.writeCanvas("server-mod-name: Canvas\n");
        this.assertNetwork(false, false);
        this.writeCanvas("networking:\n  purpur-alternative-keepalive: true\n");
        this.assertNetwork(true, false);
        this.writeCanvas("networking:\n  filter-velocity-packet: true\n");
        this.assertNetwork(false, true);
        Files.writeString(this.own(), "network:\n  lenient-keepalive: true\n  filter-velocity: false\n");
        this.assertNetwork(true, false);
        Files.writeString(this.own(), "compat:\n  canvas-config: false\n");
        this.assertNetwork(false, false);
        Files.writeString(this.own(), "network:\n  filter-velocity: sometimes\n");
        assertThrows(IllegalStateException.class, this::load);
    }

    /** CanvasMC 的預設值是顯示，和 Folia 不同，所以沒有寫這一項的檔案也要照做。 */
    @Test
    void loadingScreenFollowsCanvas() throws IOException {
        this.load();
        assertFalse(LightConeConfig.get().travel.loadingScreen());
        assertTrue(Files.readString(this.own()).contains("loading-screen: auto"));
        this.writeCanvas("server-mod-name: Canvas\n");
        this.load();
        assertTrue(LightConeConfig.get().travel.loadingScreen());
        this.writeCanvas("display-world-load-screen-for-cross-region-transfers: false\n");
        this.load();
        assertFalse(LightConeConfig.get().travel.loadingScreen());
        Files.writeString(this.own(), "travel:\n  loading-screen: true\n");
        this.load();
        assertTrue(LightConeConfig.get().travel.loadingScreen());
    }

    private void assertNetwork(final boolean lenientKeepalive, final boolean filterVelocity) throws IOException {
        this.load();
        assertEquals(new LightConeConfig.Network(lenientKeepalive, filterVelocity), LightConeConfig.get().network);
    }

    /** 每次載入都確認 CanvasMC 的檔案沒有被動過。 */
    private boolean load() throws IOException {
        final boolean file = Files.isRegularFile(this.canvas());
        final byte[] before = file ? Files.readAllBytes(this.canvas()) : null;
        LightConeConfig.load(this.own());
        if (file) {
            assertArrayEquals(before, Files.readAllBytes(this.canvas()));
            assertEquals(OLD, Files.getLastModifiedTime(this.canvas()));
        }
        assertEquals(LightConeConfig.get().plugins.blockStateSnapshots(), LightConeConfig.blockStateSnapshots());
        return LightConeConfig.blockStateSnapshots();
    }

    private void writeCanvas(final String yaml) throws IOException {
        this.writeCanvas(yaml.getBytes(StandardCharsets.UTF_8));
    }

    private void writeCanvas(final byte[] bytes) throws IOException {
        Files.write(this.canvas(), bytes);
        Files.setLastModifiedTime(this.canvas(), OLD);
    }

    private Path own() {
        return this.dir.resolve("lightcone.yml");
    }

    private Path canvas() {
        return this.dir.resolve("canvas-server.yml");
    }
}
