package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 外掛把伺服器的排程器換成別的類別：核心照常執行與關閉，外掛停用時兩邊的工作都取消。 */
class CorePartsTest {

    private final List<String> calls = new ArrayList<>();
    private final CraftScheduler own = new CraftScheduler() {
        @Override
        public void cancelTasks(final Plugin plugin) {
            CorePartsTest.this.calls.add("核心的 cancelTasks");
        }
    };
    private BukkitScheduler current;
    private Server before;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Field server() throws Exception {
        final Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        return field;
    }

    @BeforeEach
    void start() throws Exception {
        this.before = (Server)server().get(null);
        this.current = (BukkitScheduler)Proxy.newProxyInstance(this.getClass().getClassLoader(), new Class<?>[] {BukkitScheduler.class}, (proxy, method, args) -> {
            if (method.getName().equals("equals")) {
                return proxy == args[0];
            }
            this.calls.add(method.getName());
            return null;
        });
        final Server server = (Server)Proxy.newProxyInstance(this.getClass().getClassLoader(), new Class<?>[] {Server.class}, (proxy, method, args) ->
            method.getName().equals("getScheduler") ? this.current : null);
        server().set(null, server);
        CoreParts.remember(this.own, null, null);
    }

    @AfterEach
    void stop() throws Exception {
        server().set(null, this.before);
        CoreParts.remember(null, null, null);
    }

    private static Plugin plugin() {
        return (Plugin)Proxy.newProxyInstance(CorePartsTest.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> 1;
            case "isEnabled" -> true;
            case "getName", "toString" -> "測試";
            default -> null;
        });
    }

    @Test
    void 排程器被換掉之後核心仍用自己的() {
        assertSame(this.own, CoreParts.scheduler());
        CoreParts.scheduler().mainThreadHeartbeat();
        assertTrue(CoreParts.activeWorkers().isEmpty());
        assertTrue(this.calls.isEmpty());
        assertSame(this.current, Bukkit.getScheduler()); // 外掛拿到的是它換上去的
    }

    @Test
    void 停用外掛時兩邊的工作都取消() {
        CoreParts.cancelTasks(plugin());
        assertEquals(List.of("核心的 cancelTasks", "cancelTasks"), this.calls);
    }

    @Test
    void 沒有被換掉時只取消一次() {
        this.current = this.own;
        CoreParts.cancelTasks(plugin());
        assertEquals(List.of("核心的 cancelTasks"), this.calls);
    }

    @Test
    void 認得內建功能的外掛() {
        assertTrue(KnownPlugins.isBuiltIn("FoliaForAll"));
        assertTrue(KnownPlugins.isBuiltIn("FoliaBridge"));
        assertFalse(KnownPlugins.isBuiltIn("Essentials"));
    }
}
