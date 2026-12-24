package lightcone.plugin;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import lightcone.config.LightConeConfig;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.PluginClassLoader.MissingClassMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CanvasSupportTest {

    private static final String EVENT = "io.canvasmc.canvas.event.EntityTeleportAsyncEvent";

    @TempDir
    Path dir;

    private static PluginDescriptionFile describe(final String folia, final String canvas) throws InvalidDescriptionException {
        return new PluginDescriptionFile(new StringReader("name: Test\nversion: 1\nmain: example.Main\n"
            + (folia == null ? "" : "folia-supported: " + folia + "\n") + (canvas == null ? "" : "canvas-supported: " + canvas + "\n")));
    }

    /** 和 Canvas 相同：沒寫 folia-supported 或寫 false 時才看 canvas-supported。最後一欄是設定關閉時的結果。 */
    @ParameterizedTest
    @CsvSource({",,false,false", ",true,true,false", ",false,false,false", "false,true,true,false", "true,false,true,true", "true,,true,true", "true,true,true,true"})
    void 標示(final String folia, final String canvas, final boolean on, final boolean off) throws InvalidDescriptionException {
        final PluginDescriptionFile description = describe(folia, canvas);
        assertEquals(on, description.isFoliaSupported());
        description.lightcone$ignoreCanvasSupported();
        assertEquals(off, description.isFoliaSupported());
    }

    /** 只標示支援 Folia 的外掛問「和 Paper 相容嗎」時，要得到和 Folia 相同的回答。 */
    @ParameterizedTest
    @CsvSource({",,false", "true,,false", "true,false,false", ",true,true", "true,true,true"})
    void 只有自己標示的才照Canvas回答(final String folia, final String canvas, final boolean expected) throws InvalidDescriptionException {
        final PluginDescriptionFile description = describe(folia, canvas);
        assertEquals(expected, PluginTiers.isCanvasSupported(description));
        description.lightcone$ignoreCanvasSupported();
        assertFalse(PluginTiers.isCanvasSupported(description));
        assertFalse(PluginTiers.isCanvasSupported(null));
    }

    @Test
    void 排隊的外掛看不到這些類別() {
        assertTrue(PaperView.isHidden(EVENT));
        assertTrue(PaperView.isHidden("io.canvasmc.canvas.region.WorldRegionizer"));
        assertFalse(PaperView.isHidden("io.canvasmc.other.Library"));
        assertThrows(ClassNotFoundException.class, () -> PaperView.forName(EVENT, false, CanvasSupportTest.class.getClassLoader()));
    }

    /** 外掛的函式庫常這樣包裝伺服器與世界。JDK 要找得到方法用到的每個類別，否則整個代理都建立不了。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 看不到這些類別時仍然可以代理伺服器與世界(final boolean queued) throws Exception {
        final ClassLoader view = queued ? PaperView.INSTANCE : CanvasView.INSTANCE;
        try (URLClassLoader plugin = new URLClassLoader(new URL[0], view)) {
            assertThrows(ClassNotFoundException.class, () -> plugin.loadClass("io.canvasmc.canvas.region.WorldRegionizer"));
            final InvocationHandler handler = (proxy, method, args) -> method.getReturnType() == String.class ? method.getName() : null;
            final Server server = (Server)Proxy.newProxyInstance(plugin, new Class<?>[] {Server.class}, handler);
            assertEquals("getName", server.getName());
            server.unloadWorldAsync("world", true, result -> {});
            final World world = (World)Proxy.newProxyInstance(plugin, new Class<?>[] {World.class}, handler);
            assertEquals("getName", world.getName());
            assertNull(world.getRegionizer());

            // 介面用到的那幾個類別，之後 JVM 會直接從這個載入器的紀錄回答，藏不住；其他的照舊
            assertThrows(ClassNotFoundException.class, () -> Class.forName(EVENT, false, plugin));
            assertThrows(ClassNotFoundException.class, () -> plugin.loadClass(EVENT));
            assertNull(plugin.getResource("io/canvasmc/canvas/region/WorldRegionizer.class"));
        }
    }

    @Test
    void 關閉時只少了這些類別() throws ClassNotFoundException {
        assertThrows(ClassNotFoundException.class, () -> Class.forName(EVENT, false, CanvasView.INSTANCE));
        assertNull(CanvasView.INSTANCE.getResource(EVENT.replace('.', '/') + ".class"));
        assertSame(io.papermc.paper.threadedregions.RegionizedServer.class,
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false, CanvasView.INSTANCE));
    }

    /** 類別是被設定關掉的，錯誤訊息要說出來，否則看起來像外掛壞了。 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 找不到類別時說明原因(final boolean queued) throws IOException {
        final MissingClassMessage view = (MissingClassMessage)(queued ? PaperView.INSTANCE : CanvasView.INSTANCE);
        assertEquals(EVENT, view.missingMessage(EVENT));
        try {
            LightConeConfig.load(Files.writeString(this.dir.resolve("off.yml"), "plugins:\n  canvas-api: false\n"));
            assertTrue(view.missingMessage(EVENT).startsWith(EVENT + "（"));
            assertTrue(view.missingMessage(EVENT).contains("plugins.canvas-api"));
            assertEquals("example.Missing", view.missingMessage("example.Missing"));
        } finally {
            LightConeConfig.load(this.dir.resolve("defaults.yml"));
        }
    }
}
