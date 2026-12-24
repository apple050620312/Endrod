package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.config.LightConeConfig;
import lightcone.schedule.ChunkFuture;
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

    /** 其他區域都停著，排進去的動作要等這個工作結束才會執行，外掛在工作裡等結果就永遠等不到。 */
    @Test
    void 同步工作要到區塊時後續動作當場執行() throws Exception {
        final List<Object> seen = new ArrayList<>();
        final CompletableFuture<String> earlier = ChunkFuture.create(null, 0, 0);
        assertInstanceOf(ChunkFuture.class, earlier);
        earlier.complete("先前要的");
        this.scheduler.runTask(this.plugin, () -> {
            final CompletableFuture<String> now = ChunkFuture.create(null, 0, 0);
            now.complete("工作裡要的");
            seen.add(now.thenApply(chunk -> chunk + "！").getNow("沒有執行"));
            seen.add(earlier.thenApply(chunk -> chunk + "！").getNow("沒有執行"));
        });
        this.tick();
        assertEquals(List.of("工作裡要的！", "先前要的！"), seen);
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

    private void limit(final int millis) throws Exception {
        final Path file = this.dir.resolve("limit.yml");
        Files.writeString(file, "plugins:\n  sync-task-limit-millis: " + millis + "\n");
        LightConeConfig.load(file);
    }

    private static void sleep(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 件數夠多才會延後，所以先排 100 件；最後一件用完這個 tick 的時間。 */
    private void fallBehind() {
        for (int i = 0; i < 99; i++) {
            this.scheduler.runTask(this.plugin, () -> {});
        }
        this.scheduler.runTask(this.plugin, () -> sleep(30L));
    }

    /** 重複、延遲、取消與工作裡再排的工作混在一起，每件都花一點時間。 */
    private List<String> mixedTasks(final int limit) throws Exception {
        this.limit(limit);
        final List<String> seen = new ArrayList<>();
        this.fallBehind();
        final BukkitTask[] tasks = new BukkitTask[40];
        for (int i = 0; i < tasks.length; i++) {
            final int id = i;
            tasks[i] = this.scheduler.runTaskLater(this.plugin, () -> {
                seen.add("task" + id);
                sleep(1L);
                if (id % 5 == 0) {
                    this.scheduler.runTask(this.plugin, () -> seen.add("nested" + id));
                }
                if (id % 7 == 0) {
                    this.scheduler.cancelTask(tasks[id + 3].getTaskId());
                }
            }, 1L + i / 20 * 100L);
        }
        for (int i = 0; i < 200; i++) {
            this.tick();
        }
        return seen;
    }

    @Test
    void 延後的工作順序不變也不會少() throws Exception {
        final List<String> expected = this.mixedTasks(0);
        assertEquals(40 - 6 + 7, expected.size()); // 取消 6 件，其中一件本來會再排一件
        assertEquals(expected, this.mixedTasks(5));
    }

    @Test
    void 工作太多的外掛只拖慢自己() throws Exception {
        this.limit(20);
        final Plugin other = plugin("other");
        final int[] flood = {0};
        final int[] ticks = {0};
        final int[] later = {0};
        for (int i = 0; i < 200; i++) {
            this.scheduler.runTask(this.plugin, () -> {
                flood[0]++;
                sleep(1L);
            });
        }
        this.scheduler.runTaskLater(this.plugin, () -> later[0] = flood[0], 2L);
        this.scheduler.runTaskTimer(other, () -> ticks[0]++, 1L, 1L);
        this.tick();
        assertTrue(flood[0] < 200);
        assertEquals(1, ticks[0]);
        int count = 1;
        for (int last = flood[0]; flood[0] < 200; last = flood[0]) {
            this.tick();
            count++;
            assertTrue(flood[0] > last, "每個 tick 都要有進展");
            assertEquals(count, ticks[0]);
        }
        this.tick();
        assertEquals(200, later[0], "同一個外掛較晚的工作不可以插到前面");
    }

    @Test
    void 只有幾件很久的工作時當場做完() throws Exception {
        this.limit(20);
        final List<String> seen = new ArrayList<>();
        this.scheduler.runTask(this.plugin, () -> sleep(30L));
        this.scheduler.runTask(this.plugin, () -> seen.add("loaded"));
        this.scheduler.runTask(plugin("other"), () -> seen.add("hooked"));
        this.tick();
        assertEquals(List.of("loaded", "hooked"), seen);
    }

    /** 送得和做得一樣快時，沒有上限的心跳不會結束。 */
    @Test
    void 背景執行緒一直送件時心跳仍會結束() throws Exception {
        this.limit(20);
        final boolean[] stop = {false};
        final int[] sent = {0};
        final int[] done = {0};
        final Thread producer = new Thread(() -> {
            while (!stop[0] && sent[0] < 1_000_000) {
                if (sent[0] - done[0] < 1_000) {
                    this.scheduler.runTask(this.plugin, () -> done[0]++);
                    sent[0]++;
                }
                Thread.yield();
            }
        });
        producer.start();
        final long start = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            this.tick();
        }
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10L));
        stop[0] = true;
        producer.join();
        for (int i = 0; i < 100 && done[0] < sent[0]; i++) {
            this.tick();
        }
        assertEquals(sent[0], done[0]);
    }

    @Test
    void 延後的工作可以取消() throws Exception {
        this.limit(20);
        final List<String> seen = new ArrayList<>();
        this.fallBehind();
        final BukkitTask cancelled = this.scheduler.runTask(this.plugin, () -> seen.add("cancelled"));
        this.scheduler.runTask(this.plugin, () -> seen.add("last"));
        this.tick();
        assertEquals(List.of(), seen);
        assertTrue(this.scheduler.isQueued(cancelled.getTaskId()));
        this.scheduler.cancelTask(cancelled.getTaskId());
        this.tick();
        assertEquals(List.of("last"), seen);
        assertFalse(this.scheduler.isQueued(cancelled.getTaskId()));
        this.fallBehind();
        this.scheduler.runTask(this.plugin, () -> seen.add("disabled"));
        this.tick();
        this.scheduler.cancelTasks(this.plugin);
        this.tick();
        assertEquals(List.of("last"), seen);
        assertEquals(List.of(), this.scheduler.getPendingTasks());
    }

    @Test
    void 關閉時和原本一樣丟出例外() throws Exception {
        this.configure(false);
        assertThrows(UnsupportedOperationException.class, () -> this.scheduler.runTask(this.plugin, () -> {}));
        assertThrows(UnsupportedOperationException.class, () -> this.scheduler.runTaskAsynchronously(this.plugin, () -> {}));
        assertFalse(PluginTiers.hasQueued());
    }
}
