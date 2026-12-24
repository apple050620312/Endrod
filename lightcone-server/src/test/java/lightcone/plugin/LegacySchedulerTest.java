package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.config.LightConeConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import net.minecraft.server.TickTask;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 標示支援區域執行緒、卻仍使用 {@code BukkitScheduler} 的外掛。 */
class LegacySchedulerTest {

    @TempDir
    Path dir;
    private final CraftScheduler scheduler = new CraftScheduler();
    private final Plugin plugin = plugin("supported");

    private static Plugin plugin(final String name) {
        final PluginDescriptionFile meta = new PluginDescriptionFile(name, "1", "example.Main");
        return (Plugin)Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getDescription", "getPluginMeta" -> meta;
            case "getName" -> name;
            case "isEnabled" -> true;
            case "getLogger" -> Logger.getLogger(name);
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> null;
        });
    }

    private void configure(final boolean legacy) throws Exception {
        final Path file = this.dir.resolve(legacy + ".yml");
        Files.writeString(file, "plugins:\n  legacy-scheduler: " + legacy + "\n");
        LightConeConfig.load(file);
    }

    private static void set(final String name, final boolean value) throws Exception {
        final Field field = PluginTiers.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    @BeforeEach
    void start() throws Exception {
        this.configure(true);
        set("active", true);
        set("commandsOnly", true);
    }

    @AfterEach
    void stop() throws Exception {
        set("active", false);
        set("commandsOnly", false);
        set("scheduledWork", false);
        final Field scheduled = PluginTiers.class.getDeclaredField("SCHEDULED");
        scheduled.setAccessible(true);
        ((Set<?>)scheduled.get(null)).clear();
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    /** 在區域執行緒上前進一個 tick。 */
    private void tick() throws Exception {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        new TickThread(() -> {
            try {
                this.scheduler.mainThreadHeartbeat();
                done.complete(null);
            } catch (final Throwable e) {
                done.completeExceptionally(e);
            }
        }, "global").start();
        done.get(30L, TimeUnit.SECONDS);
    }

    @Test
    void 同步工作以排隊外掛的身分停住其他區域執行() throws Exception {
        final List<Object> seen = new ArrayList<>();
        this.scheduler.runTask(this.plugin, () -> {
            seen.add(PluginContext.inPluginCode());
            seen.add(PluginCalls.GATE.isExclusive());
        });
        this.tick();
        assertEquals(List.of(true, true), seen);
        assertFalse(PluginTiers.isQueued(this.plugin), "其餘程式碼不排隊");
        assertTrue(PluginTiers.mayReachOthers());
        assertFalse(PluginTiers.hasQueued(), "不可以連累其他標示支援的外掛");
        assertFalse(ActionHold.isActive());
    }

    @Test
    void 同步工作再交給伺服器的工作也停住其他區域() throws Exception {
        final List<Object> seen = new ArrayList<>();
        assertFalse(MainTasks.isAvailable());
        this.scheduler.runTask(this.plugin, () -> {
            seen.add(MainTasks.isAvailable());
            MainTasks.schedule(new TickTask(0, () -> seen.add(PluginCalls.GATE.isExclusive())));
        });
        this.tick();
        assertFalse(MainTasks.isAvailable(), "其他程式碼仍然和原本一樣丟出例外");
        final CompletableFuture<Void> done = new CompletableFuture<>();
        new TickThread(() -> {
            MainTasks.tick();
            done.complete(null);
        }, "global").start();
        done.get(30L, TimeUnit.SECONDS);
        assertEquals(List.of(true, true), seen);
    }

    @Test
    void 延遲與重複工作可以取消() throws Exception {
        final List<String> seen = new ArrayList<>();
        this.scheduler.runTaskLater(this.plugin, () -> seen.add("later"), 2L);
        final BukkitTask[] timer = new BukkitTask[1];
        timer[0] = this.scheduler.runTaskTimer(this.plugin, () -> {
            seen.add("timer");
            if (seen.size() > 3) {
                this.scheduler.cancelTask(timer[0].getTaskId());
            }
        }, 1L, 1L);
        final BukkitTask never = this.scheduler.runTaskLater(this.plugin, () -> seen.add("never"), 2L);
        this.scheduler.cancelTask(never.getTaskId());
        for (int i = 0; i < 6; i++) {
            this.tick();
        }
        assertEquals(List.of("timer", "later", "timer", "timer"), seen);
        assertFalse(this.scheduler.isQueued(timer[0].getTaskId()));
    }

    @Test
    void 非同步工作在自己的執行緒執行() throws Exception {
        final CountDownLatch ran = new CountDownLatch(1);
        final boolean[] inside = {true};
        this.scheduler.runTaskAsynchronously(this.plugin, () -> {
            inside[0] = PluginContext.inPluginCode();
            ran.countDown();
        });
        this.tick();
        assertTrue(ran.await(30L, TimeUnit.SECONDS));
        assertFalse(inside[0]);
    }

    @Test
    void 關閉時和原本一樣丟出例外() throws Exception {
        this.configure(false);
        assertThrows(UnsupportedOperationException.class, () -> this.scheduler.runTask(this.plugin, () -> {}));
        assertThrows(UnsupportedOperationException.class, () -> this.scheduler.runTaskAsynchronously(this.plugin, () -> {}));
        assertFalse(PluginTiers.hasQueued());
    }
}
