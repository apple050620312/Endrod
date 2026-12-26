package lightcone.event;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import lightcone.config.LightConeConfig;
import lightcone.plugin.PluginTiers;
import io.canvasmc.canvas.event.EntityPortalAsyncEvent;
import io.canvasmc.canvas.event.PlayerRespawnAsyncEvent;
import io.canvasmc.canvas.event.world.WorldUnloadAsyncEvent;
import io.canvasmc.canvas.event.EntityPostTeleportAsyncEvent;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.bukkit.Location;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 同時監聽兩種事件的外掛，在 Canvas 不觸發 Paper 事件的路徑上只收到一次通知。 */
class CanvasEventsTest {

    private final Plugin both = plugin();
    private final Plugin paperOnly = plugin();
    private final RegisteredListener bothPaper = listener(this.both);
    private final RegisteredListener onlyPaper = listener(this.paperOnly);
    private final RegisteredListener[] all = {this.bothPaper, this.onlyPaper};

    private static Plugin plugin() {
        return (Plugin)Proxy.newProxyInstance(CanvasEventsTest.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) ->
            switch (method.getName()) {
                case "isEnabled" -> true;
                case "getName" -> "CanvasEventsTest-" + System.identityHashCode(proxy);
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> method.getReturnType() == boolean.class ? false : null;
            });
    }

    private static RegisteredListener listener(final Plugin plugin) {
        return new RegisteredListener(new Listener() {}, (listener, event) -> {}, EventPriority.NORMAL, plugin, false);
    }

    private static Event teleport() {
        final Location here = new Location(null, 0.0, 0.0, 0.0);
        return new PlayerTeleportEvent(null, here, here);
    }

    private RegisteredListener[] during(final int groups, final Event event) {
        return CanvasEvents.expect(PlayerTeleportEvent.class, groups, () -> CanvasEvents.select(event, this.all));
    }

    private void listenToCanvas() {
        EntityPostTeleportAsyncEvent.getHandlerList().register(listener(this.both));
    }

    @TempDir
    Path dir;

    @AfterEach
    void clear() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
        EntityPostTeleportAsyncEvent.getHandlerList().unregisterAll();
        EntityPortalAsyncEvent.getHandlerList().unregisterAll();
        PlayerRespawnAsyncEvent.getHandlerList().unregisterAll();
        WorldUnloadAsyncEvent.getHandlerList().unregisterAll();
        HandlerList.bakeAll();
    }

    @Test
    void 沒有外掛監聽時不過濾也不需要事件() {
        assertFalse(CanvasEvents.wantsTeleports());
        assertSame(this.all, this.during(CanvasEvents.TELEPORT, teleport()));
    }

    @Test
    void 只擋同一個外掛的同一組() {
        this.listenToCanvas();
        assertTrue(CanvasEvents.wantsTeleports());
        assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.TELEPORT, teleport()));
        assertSame(this.all, this.during(CanvasEvents.PORTAL, teleport()));
        assertSame(this.all, this.during(CanvasEvents.NONE, teleport()));
    }

    /** Canvas 的事件不會觸發，所以外掛要收到 Paper 的事件。 */
    @Test
    void 關閉時不過濾() throws IOException {
        this.listenToCanvas();
        LightConeConfig.load(Files.writeString(this.dir.resolve("off.yml"), "plugins:\n  canvas-api: false\n"));
        assertFalse(CanvasEvents.wantsTeleports());
        assertSame(this.all, this.during(CanvasEvents.TELEPORT, teleport()));
    }

    /** 過門時也會觸發傳送事件；只監聽傳送門的外掛不需要，只監聽傳送的外掛照樣收到。 */
    @Test
    void 傳送門是另外一組() {
        EntityPortalAsyncEvent.getHandlerList().register(listener(this.both));
        assertTrue(CanvasEvents.wantsPortals());
        assertFalse(CanvasEvents.wantsTeleports());
        assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.PORTAL, teleport()));
        assertSame(this.all, this.during(CanvasEvents.TELEPORT, teleport()));
    }

    @Test
    void 重生與卸載世界各自一組() {
        PlayerRespawnAsyncEvent.getHandlerList().register(listener(this.both));
        assertTrue(CanvasEvents.wantsRespawns());
        assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.RESPAWN, teleport()));
        assertSame(this.all, this.during(CanvasEvents.UNLOAD, teleport()));
        WorldUnloadAsyncEvent.getHandlerList().register(listener(this.both));
        assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.UNLOAD, teleport()));
        assertSame(this.all, this.during(CanvasEvents.PORTAL, teleport()));
    }

    /** 上床、坐上載具在 Canvas 上也只有 Paper 的事件。 */
    @Test
    void 範圍以外的事件照常() {
        this.listenToCanvas();
        assertSame(this.all, CanvasEvents.select(teleport(), this.all));
    }

    @Test
    void 處理函式裡再觸發的事件不受影響() {
        this.listenToCanvas();
        CanvasEvents.expect(PlayerTeleportEvent.class, CanvasEvents.TELEPORT, () -> {
            final Event outer = teleport();
            assertEquals(1, CanvasEvents.select(outer, this.all).length);
            assertSame(this.all, CanvasEvents.select(teleport(), this.all));
            assertEquals(1, this.during(CanvasEvents.TELEPORT, teleport()).length);
            assertEquals(1, CanvasEvents.select(outer, this.all).length);
            return null;
        });
        assertSame(this.all, CanvasEvents.select(teleport(), this.all));
    }

    @Test
    void 旗標對應的分組() {
        assertEquals(CanvasEvents.TELEPORT, CanvasEvents.groupOf(Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_NO_EVENT));
        assertEquals(CanvasEvents.PORTAL, CanvasEvents.groupOf(Entity.TELEPORT_FLAG_PORTAL));
        assertEquals(CanvasEvents.NONE, CanvasEvents.groupOf(Entity.TELEPORT_FLAG_NO_CANVAS_EVENT));
        assertEquals(CanvasEvents.RESPAWN, CanvasEvents.groupOf(ServerPlayer.TELEPORT_FLAGS_PLAYER_RESPAWN | Entity.TELEPORT_FLAG_LOAD_CHUNK));
    }

    // ───── 標示支援區域執行緒的外掛要不要收到 Folia 沒有的事件 ─────

    private void load(final String name, final boolean canvas, final String own) throws IOException {
        final Path folder = Files.createTempDirectory(this.dir, name);
        if (canvas) {
            Files.writeString(folder.resolve("canvas-server.yml"), "server-mod-name: x\n");
        }
        LightConeConfig.load(Files.writeString(folder.resolve("lightcone.yml"), own));
    }

    @Test
    void 從CanvasMC換過來時標示支援的外掛收不到Paper的事件() throws IOException {
        this.load("swap", true, "");
        for (final int groups : new int[] {CanvasEvents.NONE, CanvasEvents.TELEPORT, CanvasEvents.PORTAL, CanvasEvents.RESPAWN, CanvasEvents.UNLOAD, CanvasEvents.RANDOM_TELEPORT, CanvasEvents.SAVE}) {
            assertEquals(0, this.during(groups, teleport()).length);
        }
        assertSame(this.all, CanvasEvents.select(teleport(), this.all)); // 兩邊都會觸發的事件不受影響
        assertSame(this.all, this.during(CanvasEvents.EVERYONE, teleport())); // CanvasMC 做不到的事情，外掛沒有別的方法知道
    }

    @Test
    void 排隊的外掛照常收到() throws Exception {
        this.load("swap", true, "");
        final java.lang.reflect.Field names = lightcone.plugin.PluginTiers.class.getDeclaredField("QUEUED"), active = lightcone.plugin.PluginTiers.class.getDeclaredField("active");
        names.setAccessible(true);
        active.setAccessible(true);
        @SuppressWarnings("unchecked")
        final java.util.Set<String> queued = (java.util.Set<String>)names.get(null);
        final boolean before = active.getBoolean(null);
        queued.add(this.paperOnly.getName());
        active.setBoolean(null, true);
        PlayerTeleportEvent.getHandlerList().register(this.onlyPaper);
        try {
            assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.TELEPORT, teleport()));
            assertTrue(TravelEvents.heard(PlayerTeleportEvent.getHandlerList()));
        } finally {
            PlayerTeleportEvent.getHandlerList().unregister(this.onlyPaper);
            active.setBoolean(null, before);
            queued.remove(this.paperOnly.getName());
        }
    }

    /** Folia 吃下歌萊果時會觸發傳送事件，只有 CanvasMC 不觸發。 */
    @Test
    void 關閉時照Folia() throws IOException {
        this.load("off", false, "events:\n  native-plugins: false\n");
        assertEquals(0, this.during(CanvasEvents.TELEPORT, teleport()).length);
        assertEquals(0, this.during(CanvasEvents.NONE, teleport()).length);
        assertSame(this.all, this.during(CanvasEvents.RANDOM_TELEPORT, teleport()));
        this.listenToCanvas();
        assertArrayEquals(new RegisteredListener[] {this.onlyPaper}, this.during(CanvasEvents.RANDOM_TELEPORT, teleport()));
        assertSame(this.all, this.during(CanvasEvents.SAVE, teleport())); // 儲存世界也是，而且不屬於 Canvas 外掛 API 的任何一組
    }

    @Test
    void 有沒有人要聽也照同樣的規則() throws IOException {
        PlayerTeleportEvent.getHandlerList().register(this.onlyPaper);
        try {
            assertTrue(TravelEvents.heard(PlayerTeleportEvent.getHandlerList()));
            this.load("swap", true, "");
            assertFalse(TravelEvents.heard(PlayerTeleportEvent.getHandlerList()));
            this.load("chosen", true, "events:\n  native-plugins: true\n");
            assertTrue(TravelEvents.heard(PlayerTeleportEvent.getHandlerList()));
        } finally {
            PlayerTeleportEvent.getHandlerList().unregister(this.onlyPaper);
        }
    }

    /** 只剩收不到通知的外掛在監聽時，不必先取得執行權。 */
    @Test
    void 收不到通知的外掛不算有人要聽() throws IOException {
        final HandlerList handlers = WorldSaveEvent.getHandlerList();
        assertFalse(CanvasEvents.isHeard(handlers, CanvasEvents.EVERYONE));
        handlers.register(this.onlyPaper);
        try {
            assertTrue(CanvasEvents.isHeard(handlers, CanvasEvents.NONE));
            assertTrue(CanvasEvents.isHeard(handlers, CanvasEvents.SAVE));
            this.load("swap", true, "");
            assertFalse(CanvasEvents.isHeard(handlers, CanvasEvents.NONE));
            assertFalse(CanvasEvents.isHeard(handlers, CanvasEvents.SAVE));
            assertTrue(CanvasEvents.isHeard(handlers, CanvasEvents.EVERYONE));
        } finally {
            handlers.unregister(this.onlyPaper);
        }
    }

    /** 啟動時的那一次存檔，CanvasMC 也會通知標示支援的外掛。 */
    @Test
    void 啟動時的存檔照常通知() throws ReflectiveOperationException {
        final Field sealed = PluginTiers.class.getDeclaredField("sealed");
        sealed.setAccessible(true);
        final boolean before = sealed.getBoolean(null);
        try {
            sealed.setBoolean(null, false);
            assertEquals(CanvasEvents.EVERYONE, CanvasEvents.saving());
            PluginTiers.seal();
            assertEquals(CanvasEvents.SAVE, CanvasEvents.saving());
        } finally {
            sealed.setBoolean(null, before);
        }
    }

    /** Canvas 自己的事件不受影響，否則專門支援 Canvas 的外掛會失效。 */
    @Test
    void Canvas的事件照常() throws IOException {
        this.listenToCanvas();
        this.load("swap", true, "");
        assertTrue(CanvasEvents.wantsTeleports());
        assertTrue(CanvasEvents.wantsArrivals());
    }
}
