package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.logging.Logger;
import lightcone.config.LightConeConfig;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.craftbukkit.scheduler.CraftTask;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 同步工作太多的外掛延後執行。上限是 0 時和 Paper 一樣當場做完，用來當對照。 */
class TaskBacklogsTest {

    @TempDir
    Path dir;
    private CraftScheduler scheduler = new CraftScheduler();
    private final Plugin a = plugin("A");
    private final Plugin b = plugin("B");

    /** 和 PluginBase 一樣用名稱比較。 */
    private static Plugin plugin(final String name) {
        final PluginDescriptionFile meta = new PluginDescriptionFile(name, "1", "example.Main");
        return (Plugin)Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getDescription", "getPluginMeta" -> meta;
            case "getName" -> name;
            case "isEnabled" -> true;
            case "getLogger" -> Logger.getLogger(name);
            case "hashCode" -> name.hashCode();
            case "equals" -> args[0] instanceof final Plugin other && other.getName().equals(name);
            default -> null;
        });
    }

    private static void set(final String name, final boolean value) throws Exception {
        final Field field = PluginTiers.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    @BeforeEach
    void start() throws Exception {
        this.limit(0);
        set("active", true);
        set("commandsOnly", true);
        set("loaded", true);
    }

    @AfterEach
    void stop() throws Exception {
        set("active", false);
        set("commandsOnly", false);
        set("loaded", false);
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private void limit(final int millis) throws Exception {
        final Path file = this.dir.resolve("limit.yml");
        Files.writeString(file, "plugins:\n  sync-task-limit-millis: " + millis + "\n");
        LightConeConfig.load(file);
    }

    private void restart(final int millis) throws Exception {
        this.scheduler = new CraftScheduler();
        this.limit(millis);
    }

    /** @return 花了幾毫秒 */
    private static long on(final Runnable run) throws Exception {
        final CompletableFuture<Long> done = new CompletableFuture<>();
        new TickThread(() -> {
            final long start = System.nanoTime();
            try {
                run.run();
                done.complete((System.nanoTime() - start) / 1_000_000L);
            } catch (final Throwable e) {
                done.completeExceptionally(e);
            }
        }, "global").start();
        return done.get(60L, TimeUnit.SECONDS);
    }

    private long tick() throws Exception {
        return on(this.scheduler::mainThreadHeartbeat);
    }

    private static void spin(final double millis) {
        final long end = System.nanoTime() + (long)(millis * 1e6);
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    private void busy(final Plugin plugin, final int tasks) {
        for (int i = 0; i < tasks; i++) {
            this.scheduler.runTask(plugin, () -> spin(0.3));
        }
    }

    private Map<?, ?> backlogs() throws Exception {
        final Field backlogs = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
        backlogs.setAccessible(true);
        final Field map = TaskBacklogs.class.getDeclaredField("backlogs");
        map.setAccessible(true);
        return (Map<?, ?>)map.get(backlogs.get(this.scheduler));
    }

    /** 每筆資料由兩件工作接著改完，計時器不可以看到只改一半的。 */
    private int halfDone(final int limit) throws Exception {
        this.restart(limit);
        final int[] open = {0};
        final int[] seen = {0};
        this.scheduler.runTaskTimer(this.a, () -> seen[0] += open[0], 0L, 1L);
        for (int i = 0; i < 300; i++) {
            this.scheduler.runTask(this.a, () -> {
                open[0]++;
                spin(0.3);
                this.scheduler.runTask(this.a, () -> open[0]--);
            });
        }
        for (int i = 0; i < 60; i++) {
            this.tick();
        }
        return seen[0];
    }

    @Test
    void 計時器看不到做到一半的資料() throws Exception {
        assertEquals(0, this.halfDone(0));
        assertEquals(0, this.halfDone(20));
    }

    private List<String> cleanup(final int limit) throws Exception {
        this.restart(limit);
        final List<String> seen = new ArrayList<>();
        this.scheduler.runTask(this.a, () -> this.scheduler.runTaskLater(this.a, () -> seen.add("cleanup"), 2L));
        this.busy(this.a, 300);
        this.scheduler.runTask(this.a, () -> this.scheduler.runTask(this.a, () -> seen.add("use")));
        for (int i = 0; i < 60; i++) {
            this.tick();
        }
        return seen;
    }

    @Test
    void 先排的延遲工作不會插到同一個tick的工作前面() throws Exception {
        assertEquals(List.of("use", "cleanup"), this.cleanup(0));
        assertEquals(List.of("use", "cleanup"), this.cleanup(20));
    }

    @Test
    void 趕上之後間隔不變() throws Exception {
        this.limit(20);
        final List<Integer> at = new ArrayList<>();
        final int[] now = {0};
        this.busy(this.a, 300);
        for (int i = 1; i <= 5; i++) {
            this.scheduler.runTaskLater(this.a, () -> at.add(now[0]), i);
        }
        for (; now[0] < 60; now[0]++) {
            this.tick();
        }
        assertEquals(5, at.size());
        assertTrue(at.getFirst() > 0);
        for (int i = 1; i < 5; i++) {
            assertEquals(at.getFirst() + i, at.get(i));
        }
    }

    /** 單一外掛自己排的工作：隨機的延遲、計時器、巢狀工作與取消。 */
    private List<String> trace(final int seed, final int limit) throws Exception {
        this.restart(limit);
        final Random random = new Random(seed);
        final List<String> trace = new ArrayList<>();
        final List<BukkitTask> all = new ArrayList<>();
        final Runnable[] add = new Runnable[1];
        add[0] = () -> {
            final int name = all.size();
            final boolean timer = random.nextInt(15) == 0;
            final Runnable body = () -> {
                trace.add((timer ? "timer" : "task") + name);
                spin(0.02);
                if (all.size() < 900 && random.nextInt(2) == 0) {
                    add[0].run();
                }
                if (random.nextInt(10) == 0) {
                    final BukkitTask other = all.get(random.nextInt(all.size()));
                    this.scheduler.cancelTask(other.getTaskId());
                }
            };
            final long delay = random.nextInt(3) == 0 ? random.nextInt(8) : 0L;
            all.add(timer ? this.scheduler.runTaskTimer(this.a, body, delay, 1L + random.nextInt(3)) : this.scheduler.runTaskLater(this.a, body, delay));
            final long created = System.nanoTime();
            while (System.nanoTime() == created) {
                Thread.onSpinWait(); // 建立時間相同的工作本來就沒有固定順序
            }
        };
        for (int i = 0; i < 400; i++) {
            add[0].run();
        }
        for (int i = 0; i < 400 && trace.size() < 1_200; i++) {
            this.tick();
        }
        return trace;
    }

    /** 對落後的外掛來說只是一個特別長的 tick，所以整串執行紀錄必須逐項相同。 */
    @Test
    void 隨機工作的執行紀錄和當場做完時相同() throws Exception {
        for (int seed = 0; seed < 60; seed++) {
            final List<String> expected = this.trace(seed, 0);
            final List<String> actual = this.trace(seed, 1);
            final int length = Math.min(expected.size(), actual.size());
            assertTrue(length >= 400, "種子 " + seed);
            assertEquals(expected.subList(0, length), actual.subList(0, length), "種子 " + seed);
        }
    }

    private int saved(final int limit) throws Exception {
        this.restart(limit);
        final Set<Integer> saved = new HashSet<>();
        for (int i = 0; i < 300; i++) {
            final int id = i;
            this.scheduler.runTask(this.a, () -> {
                spin(0.3);
                this.scheduler.runTask(this.a, () -> saved.add(id));
            });
        }
        this.scheduler.runTaskLater(this.a, () -> saved.add(-1), 3L);
        this.tick();
        on(this.scheduler::lightcone$finishBacklogs);
        return saved.size();
    }

    @Test
    void 關閉伺服器時把那個tick做完() throws Exception {
        assertEquals(300, this.saved(0));
        assertEquals(300, this.saved(20));
    }

    @Test
    void 一直送件的外掛不會讓伺服器關不掉() throws Exception {
        this.limit(20);
        final Runnable[] endless = new Runnable[1];
        endless[0] = () -> this.scheduler.runTask(this.a, endless[0]);
        this.busy(this.a, 150);
        this.scheduler.runTask(this.a, endless[0]);
        this.tick();
        final long spent = on(() -> this.scheduler.lightcone$finishBacklogs(TimeUnit.MILLISECONDS.toNanos(200L)));
        assertTrue(spent >= 200L && spent < 10_000L, spent + " ms");
    }

    /** 全域 tick 卡在一件工作時關閉伺服器不再等它。它醒來後會繼續做，所以不可以同時補做。 */
    @Test
    void 全域tick沒有停下來時不補做() throws Exception {
        this.limit(20);
        final int tasks = 20_000;
        final AtomicIntegerArray ran = new AtomicIntegerArray(tasks);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<Throwable> thrown = Collections.synchronizedList(new ArrayList<>());
        this.busy(this.a, 150);
        this.scheduler.runTask(this.a, () -> {
            entered.countDown();
            try {
                release.await();
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        for (int i = 0; i < tasks; i++) {
            final int id = i;
            this.scheduler.runTask(this.a, () -> ran.incrementAndGet(id));
        }
        final TickThread global = new TickThread(() -> {
            try {
                for (int i = 0; i < 200; i++) {
                    this.scheduler.mainThreadHeartbeat();
                }
            } catch (final Throwable e) {
                thrown.add(e);
            }
        }, "global");
        global.start();
        assertTrue(entered.await(20L, TimeUnit.SECONDS));
        on(this.scheduler::lightcone$finishBacklogs);
        for (int i = 0; i < tasks; i++) {
            assertEquals(0, ran.get(i));
        }
        release.countDown();
        global.join(30_000L);
        assertFalse(global.isAlive());
        assertEquals(List.of(), thrown);
        for (int i = 0; i < tasks; i++) {
            assertEquals(1, ran.get(i));
        }
    }

    /** 不同外掛之間的先後可能改變：這就是不讓其他外掛一起等的代價。 */
    @Test
    void 其他外掛不等落後的外掛() throws Exception {
        this.limit(20);
        final boolean[] done = {false};
        final boolean[] other = {false};
        this.busy(this.a, 300);
        this.scheduler.runTask(this.a, () -> done[0] = true);
        this.scheduler.runTask(this.b, () -> other[0] = true);
        this.tick();
        assertFalse(done[0]);
        assertTrue(other[0]);
    }

    /** 三個外掛、執行中改設定、取消單件與整個外掛：不遺失、不重複、取消後不執行。 */
    @Test
    void 隨機操作的次數都正確() throws Exception {
        int behind = 0;
        for (int seed = 0; seed < 100; seed++) {
            final Random random = new Random(seed);
            this.restart(1 + random.nextInt(3));
            final Plugin[] plugins = {this.a, this.b, plugin("C")};
            final Set<Integer> ran = new HashSet<>();
            final Set<Integer> cancelled = new HashSet<>();
            final Set<Integer> timers = new HashSet<>();
            final Map<Integer, Integer> lastTick = new HashMap<>();
            final List<BukkitTask> all = new ArrayList<>();
            final List<String> bad = new ArrayList<>();
            final int[] now = {0};
            final Runnable[] add = new Runnable[1];
            add[0] = () -> {
                final int[] id = {0};
                final Plugin owner = plugins[random.nextInt(10) < 7 ? 0 : 1 + random.nextInt(2)];
                final boolean timer = random.nextInt(12) == 0;
                final Runnable body = () -> {
                    if (cancelled.contains(id[0])) {
                        bad.add("取消後仍執行 " + id[0]);
                    }
                    if (!ran.add(id[0]) && !timer) {
                        bad.add("重複 " + id[0]);
                    }
                    if (timer && Integer.valueOf(now[0]).equals(lastTick.put(id[0], now[0]))) {
                        bad.add("同一個 tick 兩次 " + id[0]);
                    }
                    if (!this.scheduler.isCurrentlyRunning(id[0])) {
                        bad.add("不是執行中 " + id[0]);
                    }
                    spin(random.nextInt(30) / 1000.0);
                    if (now[0] < 60 && all.size() < 1_500 && random.nextInt(3) == 0) {
                        add[0].run();
                    }
                    if (random.nextInt(12) == 0) {
                        final int other = all.get(random.nextInt(all.size())).getTaskId();
                        this.scheduler.cancelTask(other);
                        if (timer || timers.contains(other) || !ran.contains(other)) {
                            cancelled.add(other);
                        }
                        if (this.scheduler.isQueued(other)) {
                            bad.add("取消後還在排隊 " + other);
                        }
                    }
                };
                final long delay = random.nextInt(3) == 0 ? random.nextInt(8) : 0L;
                final BukkitTask task = timer ? this.scheduler.runTaskTimer(owner, body, delay, 1L + random.nextInt(3)) : this.scheduler.runTaskLater(owner, body, delay);
                id[0] = task.getTaskId();
                all.add(task);
                if (timer) {
                    timers.add(id[0]);
                }
            };
            for (int i = 0; i < 600; i++) {
                add[0].run();
            }
            for (; now[0] < 60; now[0]++) {
                if (random.nextInt(25) == 0) {
                    this.limit(random.nextInt(3));
                }
                if (random.nextInt(40) == 0) {
                    final Plugin owner = plugin(plugins[random.nextInt(3)].getName());
                    all.stream().filter(task -> task.getOwner().equals(owner) && this.scheduler.isQueued(task.getTaskId())).forEach(task -> cancelled.add(task.getTaskId()));
                    this.scheduler.cancelTasks(owner);
                }
                this.tick();
                if (!this.backlogs().isEmpty()) {
                    behind++;
                }
            }
            this.limit(0);
            for (int i = 0; i < 40; i++) {
                now[0]++;
                this.tick();
            }
            for (final BukkitTask task : all) {
                if (!cancelled.contains(task.getTaskId()) && !ran.contains(task.getTaskId())) {
                    bad.add("遺失 " + task.getTaskId());
                }
            }
            for (final BukkitTask task : this.scheduler.getPendingTasks()) {
                if (!timers.contains(task.getTaskId()) || cancelled.contains(task.getTaskId())) {
                    bad.add("殘留 " + task.getTaskId());
                }
            }
            assertEquals(List.of(), bad, "種子 " + seed);
        }
        assertTrue(behind > 100, "真的有外掛落後：" + behind);
    }

    @Test
    void 落後時停用再啟用() throws Exception {
        this.limit(20);
        final List<String> seen = new ArrayList<>();
        final Plugin renewed = plugin("A");
        this.busy(this.a, 300);
        this.scheduler.runTask(this.a, () -> seen.add("old"));
        this.scheduler.runTaskTimer(this.a, () -> seen.add("old timer"), 1L, 1L);
        this.tick();
        assertEquals(1, this.backlogs().size());
        this.scheduler.cancelTasks(this.a);
        this.scheduler.runTask(renewed, () -> seen.add("new"));
        this.scheduler.runTaskTimer(renewed, () -> seen.add("timer"), 1L, 1L);
        this.tick();
        this.tick();
        assertEquals(List.of("new", "timer"), seen);
        assertEquals(0, this.backlogs().size());
    }

    @Test
    void 等待結果的工作會完成也可以取消() throws Exception {
        this.limit(20);
        this.busy(this.a, 300);
        final boolean[] ran = {false};
        final Future<String> result = this.scheduler.callSyncMethod(this.a, () -> "ok");
        final Future<String> dropped = this.scheduler.callSyncMethod(this.a, () -> {
            ran[0] = true;
            return "dropped";
        });
        this.tick();
        assertFalse(result.isDone());
        assertTrue(dropped.cancel(false));
        for (int i = 0; i < 30; i++) {
            this.tick();
        }
        assertEquals("ok", result.get(1L, TimeUnit.SECONDS));
        assertFalse(ran[0]);
        this.busy(this.a, 300);
        final Future<String> waiting = this.scheduler.callSyncMethod(this.a, () -> "never");
        this.tick();
        assertFalse(waiting.isDone());
        this.scheduler.cancelTasks(this.a);
        assertThrows(CancellationException.class, () -> waiting.get(5L, TimeUnit.SECONDS));
    }

    /** 好幾個外掛同時落後時平分時間，不可以相加。 */
    @Test
    void 每個tick的總時間不隨落後的外掛增加() throws Exception {
        this.limit(50);
        for (int i = 0; i < 8; i++) {
            final Plugin owner = plugin("P" + i);
            for (int j = 0; j < 5_000; j++) {
                this.scheduler.runTask(owner, () -> spin(0.1));
            }
        }
        this.tick();
        assertEquals(8, this.backlogs().size());
        final List<Long> spent = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            spent.add(this.tick());
        }
        Collections.sort(spent);
        assertTrue(spent.get(2) < 80L, "上限 50 毫秒時約 20 毫秒，相加會是 160 毫秒：" + spent);
    }

    /** 搬移不可以隨件數平方成長。 */
    @Test
    void 大量排好的工作可以搬移() throws Exception {
        this.limit(1);
        final Random random = new Random(1L);
        this.busy(this.a, 100);
        for (int i = 0; i < 200_000; i++) {
            this.scheduler.runTaskLater(random.nextBoolean() ? this.a : this.b, () -> {}, 1_000L + random.nextInt(100_000));
        }
        assertTrue(this.tick() < 5_000L);
    }

    /** 別的執行緒一直送件，同時反覆落後與趕上：送件與換算 tick 的時序不可以改變順序。 */
    @Test
    void 背景送件的順序不變() throws Exception {
        final Method createdAt = Class.forName("org.bukkit.craftbukkit.scheduler.CraftTask").getDeclaredMethod("getCreatedAt");
        createdAt.setAccessible(true);
        final int tasks = 200_000;
        final List<Integer> order = new ArrayList<>();
        final long[] created = new long[tasks];
        final Thread producer = new Thread(() -> {
            try {
                for (int i = 0; i < tasks; i++) {
                    final int id = i;
                    created[i] = (long)createdAt.invoke(this.scheduler.runTask(this.a, () -> order.add(id)));
                }
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        producer.start();
        for (int i = 0; producer.isAlive() || i < 30; i++) {
            this.limit(i % 4 == 3 ? 0 : 1);
            this.tick();
        }
        this.limit(0);
        this.tick();
        assertEquals(tasks, order.size());
        assertEquals(tasks, new HashSet<>(order).size());
        for (int i = 1; i < tasks; i++) {
            final int before = order.get(i - 1);
            final int after = order.get(i);
            assertTrue(before < after || created[before] == created[after], before + " 在 " + after + " 之前");
        }
    }

    /** 每個 tick 都有新工作，而且先有一次尖峰。@return 計時器執行幾次、延遲工作在哪個 tick 執行、最後還有幾件 */
    private int[] steady(final int limit, final int plugins, final int perTick, final int spike, final int ticks) throws Exception {
        this.restart(limit);
        // 假的時鐘：結果不受電腦忙不忙影響
        final long[] clock = {0L};
        final Field field = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
        field.setAccessible(true);
        ((TaskBacklogs)field.get(this.scheduler)).clock = () -> clock[0];
        final int[] timers = new int[plugins];
        final int[] result = {Integer.MAX_VALUE, -1, 0};
        final int[] now = {0};
        for (int i = 0; i < plugins; i++) {
            final int id = i;
            final Plugin owner = plugin("S" + i);
            this.scheduler.runTaskTimer(owner, () -> timers[id]++, 1L, 1L);
            this.scheduler.runTaskLater(owner, () -> result[1] = now[0], 5L);
            for (int j = 0; j < spike; j++) {
                result[2]++;
                this.scheduler.runTask(owner, () -> {
                    result[2]--;
                    clock[0] += 1_000_000L;
                });
            }
        }
        for (; now[0] < ticks; now[0]++) {
            for (int i = 0; i < plugins; i++) {
                for (int j = 0; j < perTick; j++) {
                    result[2]++;
                    this.scheduler.runTask(plugin("S" + i), () -> {
                        result[2]--;
                        clock[0] += 1_000_000L;
                    });
                }
            }
            this.tick();
        }
        for (final int timer : timers) {
            result[0] = Math.min(result[0], timer);
        }
        return result;
    }

    /** 新增的工作低於上限時一定追得上，之後和平常一樣每個 tick 都輪到計時器。 */
    @Test
    void 一直有新工作時會追上() throws Exception {
        final int[] one = this.steady(250, 1, 150, 400, 60);
        assertEquals(0, one[2], "一個外掛每 tick 150 毫秒");
        assertTrue(one[0] >= 40 && one[1] >= 0, "計時器 " + one[0]);
        assertEquals(0, this.backlogs().size());
        final int[] four = this.steady(250, 4, 40, 400, 60);
        assertEquals(0, four[2], "四個外掛各 40 毫秒");
        assertTrue(four[0] >= 40 && four[1] >= 0, "計時器 " + four[0]);
        assertEquals(0, this.backlogs().size());
    }

    /** 外掛用延遲 1 tick 等世界處理完，所以相隔 1 tick 的工作不可以在伺服器的同一個 tick 裡做完。 */
    @Test
    void 相隔一個tick的工作不會在同一個tick執行() throws Exception {
        for (int spike = 100; spike < 300; spike += 7) {
            this.restart(20);
            final int[] now = {0};
            final List<Integer> at = new ArrayList<>();
            this.busy(this.a, spike);
            final Runnable[] next = new Runnable[1];
            next[0] = () -> {
                at.add(now[0]);
                this.scheduler.runTaskLater(this.a, next[0], 1L);
            };
            this.scheduler.runTask(this.a, next[0]);
            for (; now[0] < 40; now[0]++) {
                this.scheduler.runTask(this.a, () -> spin(3.0));
                this.tick();
            }
            assertTrue(at.size() > 10);
            assertEquals(at.size(), new HashSet<>(at).size(), at.toString());
        }
    }

    /** 落後時從別處排進來的工作，自己排一件之後，又有別的執行緒排一件。 */
    private List<String> follow(final int limit, final int spike) throws Exception {
        this.restart(limit);
        final List<String> seen = new ArrayList<>();
        this.busy(this.a, spike);
        this.tick();
        this.scheduler.runTask(this.a, () -> {
            this.scheduler.runTask(this.a, () -> seen.add("own"));
            final Thread other = new Thread(() -> this.scheduler.runTask(this.a, () -> seen.add("other")));
            other.start();
            try {
                other.join();
            } catch (final InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        for (int i = 0; i < 40; i++) {
            this.tick();
        }
        return seen;
    }

    @Test
    void 自己先排的工作先執行() throws Exception {
        assertEquals(List.of("own", "other"), this.follow(0, 100));
        for (int spike = 100; spike < 200; spike += 7) {
            assertEquals(List.of("own", "other"), this.follow(20, spike), spike + " 件");
        }
    }

    /** 新增的工作一直比上限多時追不上，但計時器與延遲工作仍會輪到。 */
    @Test
    void 追不上時計時器仍會執行() throws Exception {
        final int[] result = this.steady(20, 1, 30, 100, 200);
        assertTrue(result[2] > 1_000, "積壓 " + result[2]);
        assertTrue(result[0] >= 3 && result[1] >= 0, "計時器 " + result[0]);
    }

    @Test
    void 落後時從別處排的工作在那個tick之後才執行() throws Exception {
        this.limit(20);
        final List<String> seen = new ArrayList<>();
        this.busy(this.a, 300);
        this.scheduler.runTask(this.a, () -> this.scheduler.runTask(this.a, () -> seen.add("own")));
        this.scheduler.runTaskTimer(this.a, () -> seen.add("timer"), 0L, 100L);
        this.tick();
        this.scheduler.runTaskLater(this.a, () -> seen.add("event later"), 1L);
        this.scheduler.runTask(this.a, () -> seen.add("event"));
        for (int i = 0; i < 40; i++) {
            this.tick();
        }
        assertEquals(List.of("timer", "own", "event", "event later"), seen);
    }

    @Test
    void 關閉伺服器時也做從別處排的工作() throws Exception {
        this.limit(20);
        final List<String> seen = new ArrayList<>();
        this.busy(this.a, 300);
        this.scheduler.runTask(this.a, () -> this.scheduler.runTask(this.a, () -> seen.add("own")));
        this.tick();
        this.scheduler.runTask(this.a, () -> seen.add("event"));
        this.scheduler.runTaskLater(this.a, () -> seen.add("later"), 1L);
        on(this.scheduler::lightcone$finishBacklogs);
        assertEquals(List.of("own", "event"), seen);
    }

    /** 送件的執行緒停在「讀到 tick」與「加入佇列」之間，外掛剛好在這時趕上。 */
    private static final class Paused extends CraftScheduler {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean pause;

        @Override
        protected void addTask(final CraftTask task) {
            if (this.pause && Thread.currentThread().getName().equals("sender")) {
                this.pause = false;
                this.reached.countDown();
                try {
                    this.release.await();
                } catch (final InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            super.addTask(task);
        }
    }

    @Test
    void 趕上的瞬間送件順序不變() throws Exception {
        for (int during = 1; during <= 12; during++) {
            final Paused paused = new Paused();
            this.scheduler = paused;
            this.limit(20);
            final List<String> seen = new ArrayList<>();
            this.busy(this.a, 300);
            this.tick();
            final Thread sender = new Thread(() -> {
                paused.runTaskLater(this.a, () -> seen.add("first"), 10L);
                paused.pause = true;
                paused.runTaskLater(this.a, () -> seen.add("second"), 10L);
            }, "sender");
            sender.start();
            paused.reached.await();
            for (int i = 0; i < during; i++) {
                this.tick();
            }
            paused.release.countDown();
            sender.join();
            for (int i = 0; i < 40; i++) {
                this.tick();
            }
            assertEquals(List.of("first", "second"), seen, during + " 個 tick");
        }
    }

    @Test
    void 大量從別處排的工作可以取消() throws Exception {
        this.limit(1);
        this.busy(this.a, 200);
        this.tick();
        for (int i = 0; i < 200_000; i++) {
            this.scheduler.runTask(this.a, () -> {});
        }
        this.scheduler.cancelTasks(this.a);
        assertTrue(this.tick() < 5_000L);
        assertEquals(List.of(), this.scheduler.getPendingTasks());
    }
}
