package lightcone.event;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import lightcone.config.LightConeConfig;
import io.canvasmc.canvas.event.EntityPortalAsyncEvent;
import io.canvasmc.canvas.event.PlayerRespawnAsyncEvent;
import io.canvasmc.canvas.event.world.WorldUnloadAsyncEvent;
import io.canvasmc.canvas.event.EntityPostTeleportAsyncEvent;
import java.io.IOException;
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
}
