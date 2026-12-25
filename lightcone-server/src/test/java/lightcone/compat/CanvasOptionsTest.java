package lightcone.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import lightcone.config.LightConeConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CanvasOptionsTest {

    private static final String ALL_DEFAULT = "已讀取 CanvasMC 的設定";

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() throws IOException {
        Files.deleteIfExists(this.dir.resolve("canvas-server.yml"));
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void knowsEveryOption() {
        assertEquals(136, CanvasOptions.options("canvas-server.yml").size() + CanvasOptions.options("canvas-worlds.yml").size());
        for (final String file : new String[] {"canvas-server.yml", "canvas-worlds.yml"}) {
            for (final Map.Entry<String, CanvasOptions.Option> option : CanvasOptions.options(file).entrySet()) {
                assertFalse(option.getValue().note().isBlank(), option.getKey());
                for (final String value : option.getValue().defaults()) {
                    assertTrue(option.getValue().isDefault(value), option.getKey());
                }
            }
        }
    }

    @Test
    void saysNothingMoreWhenEverythingIsDefault() throws IOException {
        assertEquals(List.of(ALL_DEFAULT), this.describe("", ""));
        assertEquals(List.of(ALL_DEFAULT), this.describe("""
            server-mod-name: 我的伺服器
            region-scheduler:
              default-tick-rate: 20
              affinity-scheduler:
                tick-region-affinity: []
            chunk-system:
              fluid-post-processing-algorithm: FILTERED
            networking:
              filter-velocity-packet: true
              purpur-alternative-keepalive: true
            """, """
            combat:
              critical-hit-multiplier: 1.50
              mace:
                fall-distance-limit: -1
            entities:
              entity-collision-mode: vanilla
            """));
    }

    @Test
    void listsWhatIsDifferent() throws IOException {
        assertEquals(List.of(
            "已讀取 CanvasMC 的設定。以下 5 項 LightCone 沒有，效果會和 CanvasMC 不同：",
            "  canvas-server.yml 的 region-scheduler.default-tick-rate：40.0（遊戲速度，LightCone 固定每秒 20 個 tick）",
            "  canvas-server.yml 的 chunk-system.fluid-post-processing-algorithm：DISABLED（新區塊的流水怎麼處理。LightCone 照原版）",
            "  canvas-server.yml 的 brand-new.option：7（LightCone 不認得這一項）",
            "  canvas-worlds.yml 的 farming.disable-leaf-decay：true（樹葉不會凋落）",
            "  canvas-worlds.yml 的 entities.projectiles.load-chunks：[minecraft:ender_pearl]（哪些投射物會載入區塊）",
            "另外有 2 項改過的設定只影響速度或紀錄，沒有採用，不影響遊戲內容"
        ), this.describe("""
            region-scheduler:
              default-tick-rate: 40.0
              overloaded-log-millis: 100
            chunk-system:
              fluid-post-processing-algorithm: DISABLED
            brand-new:
              option: 7
            """, """
            farming:
              disable-leaf-decay: true
              crops-ignore-light-check: false
            entities:
              projectiles:
                load-chunks:
                - minecraft:ender_pearl
            waypoint-update-scale: 1.0
            """));
    }

    @Test
    void worldPatchesOnlyMentionDifferences() throws IOException {
        assertEquals(List.of(), CanvasOptions.describeWorld("minecraft:overworld", CanvasSettings.read(this.dir.resolve("missing.yml"))));
        assertEquals(List.of(), CanvasOptions.describeWorld("minecraft:overworld", this.settings("# 只有註解\n")));
        assertEquals(List.of(), CanvasOptions.describeWorld("minecraft:overworld", this.settings("farming:\n  disable-leaf-decay: false\nwaypoint-update-scale: 1.0\n")));
        assertEquals(List.of(
            "世界 minecraft:the_end 的 canvas-patch.yml 有 1 項 LightCone 沒有，效果會和 CanvasMC 不同：",
            "  canvas-patch.yml 的 farming.disable-leaf-decay：true（樹葉不會凋落）"
        ), CanvasOptions.describeWorld("minecraft:the_end", this.settings("farming:\n  disable-leaf-decay: true\n")));
    }

    @Test
    void refusesToStartWithLargerContainers() throws IOException {
        for (final String yaml : new String[] {"barrel-rows: 4", "barrel-rows: 6", "barrel-rows: \"6\"", "ender-chest-six-rows: true", "ender-chest-six-rows: true\n  ender-chest-permission-rows: true"}) {
            final Path canvas = this.write("canvas-server.yml", "purpur-containers:\n  " + yaml + "\n");
            final byte[] before = Files.readAllBytes(canvas);
            final Path own = this.dir.resolve("own/lightcone.yml");
            final String message = assertThrows(CanvasContainerException.class, () -> LightConeConfig.load(own, canvas), yaml).getMessage();
            assertTrue(message.contains(yaml.substring(0, yaml.indexOf(':'))), message);
            assertTrue(message.contains("config/lightcone.yml") && message.contains("canvas-config: false"), message);
            assertFalse(Files.exists(own.getParent()), "停止啟動時不可以建立任何檔案");
            assertEquals(java.util.HexFormat.of().formatHex(before), java.util.HexFormat.of().formatHex(Files.readAllBytes(canvas)));
        }
    }

    @Test
    void startsWhenNothingWouldBeLost() throws IOException {
        for (final String yaml : new String[] {"barrel-rows: 3", "barrel-rows: 1", "ender-chest-six-rows: false\n  ender-chest-permission-rows: true"}) {
            final Path canvas = this.write("canvas-server.yml", "purpur-containers:\n  " + yaml + "\n");
            LightConeConfig.load(this.dir.resolve("own.yml"), canvas);
        }
        final Path canvas = this.write("canvas-server.yml", "purpur-containers:\n  barrel-rows: 6\n");
        LightConeConfig.load(this.write("off.yml", "compat:\n  canvas-config: false\n"), canvas);
    }

    @Test
    void damagedFilesStopOnlyWithLargerContainers() throws IOException {
        final String damaged = "\n bad: [\n";
        for (final String yaml : new String[] {
            "purpur-containers:\n  barrel-rows: 6", "barrel-rows: 4 # 四列", "\t'barrel-rows' : \"5\"", "purpur-containers: {\"barrel-rows\": 6}", "a: 1\r\n  barrel-rows: 6\r\n",
            "barrel-rows: 3\nbarrel-rows: 6", "ender-chest-six-rows: true", "ender-chest-six-rows: yes", "{barrel-rows: 3, ender-chest-six-rows: true}", "  \"ender-chest-six-rows\": TRUE"
        }) {
            final Path canvas = this.write("canvas-server.yml", yaml + damaged);
            final Path own = this.dir.resolve("own/lightcone.yml");
            final String message = assertThrows(CanvasContainerException.class, () -> LightConeConfig.load(own, canvas), yaml).getMessage();
            assertTrue(message.contains("這個檔案的格式有問題，先修好它"), message);
            assertFalse(Files.exists(own.getParent()));
            assertEquals(yaml + damaged, Files.readString(canvas));
        }
        for (final String yaml : new String[] {
            "barrel-rows: 3\n  ender-chest-six-rows: false", "# barrel-rows: 6", "  #barrel-rows: 6\n  a: 1 # ender-chest-six-rows: true", "barrel-rows: 3 # 6", "my-barrel-rows: 6", "barrel-rows:\n# 6", ""
        }) {
            final Path canvas = this.write("canvas-server.yml", yaml + damaged);
            LightConeConfig.load(this.dir.resolve("own.yml"), canvas);
            assertFalse(CanvasSettings.read(canvas).present(), "這份檔案要真的讀不懂，才測得到：" + yaml);
        }
    }

    /** 不論什麼時候再讀一次設定，停止時都要保留原本的設定，不可以改到一半。 */
    @Test
    void keepsTheCurrentSettingsWhenRefused() throws IOException {
        final Path canvas = this.write("canvas-server.yml", "tile-entity-snapshot-creation: false\n");
        final Path own = this.dir.resolve("own.yml");
        LightConeConfig.load(own, canvas);
        final LightConeConfig current = LightConeConfig.get();
        final String written = Files.readString(own);
        this.write("canvas-server.yml", "tile-entity-snapshot-creation: true\npurpur-containers:\n  barrel-rows: 6\n");
        assertThrows(CanvasContainerException.class, () -> LightConeConfig.load(own, canvas));
        assertSame(current, LightConeConfig.get());
        assertFalse(LightConeConfig.blockStateSnapshots());
        assertEquals(written, Files.readString(own));
    }

    private List<String> describe(final String server, final String worlds) throws IOException {
        return CanvasOptions.describe(this.settings(server), this.settings(worlds));
    }

    private CanvasSettings settings(final String yaml) throws IOException {
        return CanvasSettings.read(this.write("settings.yml", yaml));
    }

    private Path write(final String name, final String text) throws IOException {
        return Files.writeString(this.dir.resolve(name), text);
    }
}
