package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import lightcone.config.LightConeConfig;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 每個外掛各配一個只照 Paper 規則寫的參考排程器，逐件比對。時間用假的時鐘，所以結果固定，也不受機器快慢影響。
 *
 * <p>測試時用 {@code -Dlightcone.backlog.seeds} 改變種子數。
 */
class TaskBacklogsRandomTest {

    private static final long MILLIS = 1_000_000L;
    private static final int MIN_TASKS = 100;

    @TempDir
    Path dir;
    private final ExecutorService background = Executors.newSingleThreadExecutor();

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
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
        set("active", true);
        set("commandsOnly", true);
        set("loaded", true);
    }

    @AfterEach
    void stop() throws Exception {
        this.background.shutdown();
        set("active", false);
        set("commandsOnly", false);
        set("loaded", false);
    }

    private static <T> T onTickThread(final Callable<T> run) throws Exception {
        final CompletableFuture<T> done = new CompletableFuture<>();
        new TickThread(() -> {
            try {
                done.complete(run.call());
            } catch (final Throwable e) {
                done.completeExceptionally(e);
            }
        }, "global").start();
        return done.get(10L, TimeUnit.MINUTES);
    }

    /** 參考排程器裡的一件工作。 */
    private static final class Entry {
        final int id;
        final long created;
        final long period;
        long next;
        int task;
        boolean cancelled;

        Entry(final int id, final long created, final long next, final long period) {
            this.id = id;
            this.created = created;
            this.next = next;
            this.period = period;
        }
    }

    /**
     * 一個外掛的參考排程器：先看預定的 tick，再看建立的先後，這個 tick 到期的全部做完才前進一格。落後期間從別處排的，等這個 tick 做完
     * 才看得到。
     */
    private static final class Reference {
        static final Comparator<Entry> ORDER = (x, y) -> x.next != y.next ? Long.compare(x.next, y.next) : Long.compare(x.created, y.created);
        final TreeSet<Entry> queue = new TreeSet<>(ORDER);
        final List<Entry> later = new ArrayList<>();
        /** 從別處剛排的，還不知道排的時候外掛是不是已經落後。 */
        final List<Entry> unseen = new ArrayList<>();
        long tick;
        /** 這個 tick 在伺服器的上一個 tick 就提早開始，只做了開頭。 */
        boolean early;
        int done;
        boolean behind;
        boolean mustFall;
        boolean mayFall;

        void add(final Entry entry, final boolean own) {
            if (own) {
                this.queue.add(entry);
            } else {
                this.unseen.add(entry);
            }
        }

        void see(final boolean behind) {
            for (final Entry entry : this.unseen) {
                if (!entry.cancelled) {
                    (behind ? this.later : this.queue).add(entry);
                }
            }
            this.unseen.clear();
            if (!behind) {
                this.queue.addAll(this.later);
                this.later.clear();
            }
        }

        void remove(final Entry entry) {
            entry.cancelled = true;
            this.queue.remove(entry);
            this.later.remove(entry);
        }

        Entry first() {
            final Entry first = this.queue.isEmpty() ? null : this.queue.first();
            return first != null && first.next <= (this.early ? this.tick - 1L : this.tick) ? first : null;
        }

        void nextTick() {
            this.tick++;
            this.queue.addAll(this.later);
            this.later.clear();
        }

        /** 現在該做的是哪一件。 */
        Entry expected() {
            if (this.first() == null && !this.early && this.later.stream().anyMatch(entry -> entry.next <= this.tick)) {
                this.nextTick();
                this.early = true;
            }
            return this.first();
        }

        /** 這個 tick 到期的件數，不算正在執行的工作剛排的。 */
        int due(final int newest) {
            return (int)this.queue.stream().filter(entry -> entry.next <= this.tick && entry.id < newest).count();
        }
    }

    /** 一場隨機測試。 */
    private final class Run {
        final Random random;
        final CraftScheduler scheduler = new CraftScheduler();
        final TaskBacklogs backlogs;
        final Map<?, ?> behind;
        final Plugin[] plugins = {plugin("A"), plugin("B"), plugin("C")};
        final Reference[] references = {new Reference(), new Reference(), new Reference()};
        final long[] offsets = new long[3];
        final List<Entry> all = new ArrayList<>();
        final List<Integer> owners = new ArrayList<>();
        final Map<String, Integer> seen = new TreeMap<>();
        final long[] now = {0L};
        long limit;
        long used;
        boolean full;
        boolean cancelled;
        int running = -1;
        int server = -1;
        int lastOwner = -1;
        final int most;
        final boolean even;
        String budget;
        Wrong wrong;

        Run(final long seed) throws Exception {
            this.random = new Random(seed);
            this.most = 500 + this.random.nextInt(900);
            this.even = this.random.nextBoolean();
            final Field field = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
            field.setAccessible(true);
            this.backlogs = (TaskBacklogs)field.get(this.scheduler);
            final Field map = TaskBacklogs.class.getDeclaredField("backlogs");
            map.setAccessible(true);
            this.behind = (Map<?, ?>)map.get(this.backlogs);
            this.backlogs.clock = () -> this.now[0];
            this.backlogs.limitMillis = () -> this.limit;
            this.limit = 2 + this.random.nextInt(20);
            for (final Reference reference : this.references) {
                reference.tick = -1L;
            }
        }

        boolean isBehind(final int owner) {
            return this.behind.containsKey(this.plugins[owner]);
        }

        void count(final String what) {
            this.seen.merge(what, 1, Integer::sum);
        }

        void add() {
            final boolean mine = this.running >= 0 && this.random.nextInt(4) != 0;
            final int owner = mine ? this.running : !this.even && this.random.nextInt(5) < 3 ? 0 : this.even ? this.random.nextInt(3) : 1 + this.random.nextInt(2);
            final boolean elsewhere = this.random.nextInt(8) == 0;
            if (!elsewhere) {
                this.add(owner, owner == this.running);
                return;
            }
            try {
                TaskBacklogsRandomTest.this.background.submit(() -> this.add(owner, false)).get();
            } catch (final Exception e) {
                throw new IllegalStateException(e);
            }
        }

        void add(final int owner, final boolean own) {
            final int id = this.all.size();
            final int kind = this.random.nextInt(12);
            final long delay = kind < 7 ? 0L : kind < 10 ? 1L : this.random.nextInt(8);
            final long period = this.random.nextInt(25) == 0 ? 1L + this.random.nextInt(4) : -1L;
            final long cost = this.random.nextInt(60) == 0 ? this.random.nextInt(8) * MILLIS : this.random.nextInt(200) * 1_000L;
            final Reference reference = this.references[owner];
            final Entry entry = new Entry(id, id, reference.tick + delay, period);
            this.all.add(entry);
            this.owners.add(owner);
            reference.add(entry, own);
            if (this.isBehind(owner)) {
                this.count(own ? "落後時自己排" : this.running >= 0 && this.running != owner ? "落後時別的外掛代排" : Thread.currentThread().getName().startsWith("pool") ? "落後時背景排" : "落後時事件排");
            }
            final Runnable body = () -> this.run(entry, owner, cost);
            if (period > 0L) {
                entry.task = this.scheduler.runTaskTimer(this.plugins[owner], body, delay, period).getTaskId();
            } else {
                entry.task = this.scheduler.runTaskLater(this.plugins[owner], body, delay).getTaskId();
            }
            final long time = System.nanoTime();
            while (System.nanoTime() == time) {
                Thread.onSpinWait(); // 建立時間相同的工作本來就沒有固定順序
            }
        }

        void look() {
            for (int owner = 0; owner < 3; owner++) {
                final Reference reference = this.references[owner];
                final boolean behind = this.isBehind(owner);
                if (behind && !reference.behind && !reference.mayFall && reference.done < MIN_TASKS) {
                    this.budget = "只有 " + reference.done + " 件就落後";
                }
                reference.behind = behind;
                reference.see(behind);
            }
        }

        /** 排程器會吃掉工作丟出的例外，所以先記下來，這個 tick 結束時才停。 */
        void run(final Entry entry, final int owner, final long cost) {
            if (this.wrong == null) {
                try {
                    this.compare(entry, owner, cost);
                } catch (final Wrong e) {
                    this.wrong = e;
                }
            }
        }

        void compare(final Entry entry, final int owner, final long cost) {
            this.look();
            final Reference reference = this.references[owner];
            final boolean wasEarly = reference.early;
            final Entry expected = reference.expected();
            if (expected != entry) {
                throw new Wrong("順序：做了 " + entry.id + "（tick " + entry.next + "），應該是 " + (expected == null ? "沒有" : expected.id + "（tick " + expected.next + "）") + "，外掛的 tick " + reference.tick);
            }
            if (reference.early && !wasEarly) {
                this.count("提早做收件匣");
            }
            if (this.isBehind(owner)) {
                this.count("落後時執行");
                if (this.lastOwner != owner && this.lastOwner >= 0 && this.isBehind(this.lastOwner)) {
                    this.count("落後的外掛輪流");
                }
            }
            this.lastOwner = owner;
            // 外掛的時鐘只有在趕上時才會跳到伺服器目前的 tick
            final long offset = this.backlogs.tickOf(this.plugins[owner], this.server) - reference.tick;
            if (offset != this.offsets[owner]) {
                throw new Wrong("時鐘：外掛的 tick 差了 " + (offset - this.offsets[owner]));
            }
            if (this.limit != 0L && this.used >= this.limit * MILLIS && (reference.behind || reference.mustFall || reference.done >= MIN_TASKS)) {
                this.budget = "時間已經用了 " + this.used / 1_000L + " 微秒，還在做已經 " + reference.done + " 件的外掛";
            }
            reference.queue.remove(entry);
            this.running = owner;
            this.cancelled = false;
            this.checkQueued(entry);
            final int newest = this.all.size();
            this.now[0] += cost;
            this.used += cost;
            if (this.all.size() < this.most) {
                for (int i = this.random.nextInt(20) < 9 ? 1 + this.random.nextInt(2) : 0; i > 0; i--) {
                    this.add();
                }
            }
            if (this.random.nextInt(25) == 0) {
                this.cancel(entry, this.random.nextInt(4) == 0 ? entry : this.all.get(this.random.nextInt(this.all.size())), wasEarly || reference.early);
            }
            if (this.random.nextInt(1_500) == 0) {
                this.cancelAll(this.random.nextInt(3));
            }
            this.running = -1;
            reference.done++;
            if (entry.period > 0L && !entry.cancelled) {
                entry.next = reference.tick + entry.period;
                reference.queue.add(entry);
            }
            if (!this.full && this.limit != 0L && this.used >= this.limit * MILLIS) {
                this.full = true;
                for (int i = 0; i < 3; i++) {
                    final Reference other = this.references[i];
                    final boolean busy = !other.behind && other.due(newest) + other.done >= MIN_TASKS;
                    // 剛取消的還沒有離開佇列，件數會差一點
                    other.mustFall = busy && !this.cancelled;
                    other.mayFall = busy || this.cancelled;
                }
            }
        }

        void cancel(final Entry running, final Entry entry, final boolean early) {
            this.cancelled = true;
            this.count(early ? entry == running ? "提早做時取消自己" : "提早做時取消別的" : "取消");
            this.references[this.owners.get(entry.id)].remove(entry);
            this.scheduler.cancelTask(entry.task);
        }

        /** 還沒做也沒有取消的工作，隨時都查得到。 */
        void checkQueued(final Entry running) {
            final Entry entry = this.all.get(this.random.nextInt(this.all.size()));
            final Reference reference = this.references[this.owners.get(entry.id)];
            final boolean queued = !entry.cancelled && (reference.queue.contains(entry) || reference.later.contains(entry) || reference.unseen.contains(entry));
            if (entry != running && this.scheduler.isQueued(entry.task) != queued) {
                throw new Wrong("查詢：" + entry.id + " 應該" + (queued ? "還在" : "不在") + "排隊");
            }
        }

        void cancelAll(final int owner) {
            this.cancelled = true;
            this.count("取消整個外掛");
            final Reference reference = this.references[owner];
            for (int i = 0; i < this.all.size(); i++) {
                if (this.owners.get(i) == owner) {
                    reference.remove(this.all.get(i));
                }
            }
            reference.unseen.clear();
            this.scheduler.cancelTasks(this.plugins[owner]);
        }

        void tick() {
            this.server++;
            this.used = 0L;
            this.full = false;
            for (int owner = 0; owner < 3; owner++) {
                final Reference reference = this.references[owner];
                final boolean behind = this.isBehind(owner);
                reference.done = 0;
                reference.mustFall = false;
                reference.mayFall = false;
                reference.behind = behind;
                reference.see(behind);
                if (reference.early) {
                    reference.early = false;
                } else if (!behind) {
                    reference.nextTick();
                }
                this.offsets[owner] = (behind ? this.backlogs.tickOf(this.plugins[owner], this.server) : this.server) - reference.tick;
            }
            final boolean[] before = {this.isBehind(0), this.isBehind(1), this.isBehind(2)};
            this.scheduler.mainThreadHeartbeat();
            if (this.wrong != null) {
                throw this.wrong;
            }
            for (int owner = 0; owner < 3; owner++) {
                final Reference reference = this.references[owner];
                if (this.isBehind(owner)) {
                    if (this.limit == 0L || this.used < this.limit * MILLIS) {
                        this.budget = "還有時間卻沒有做完";
                    }
                } else if (reference.first() != null) {
                    throw new Wrong("遺漏：" + reference.first().id + " 沒有做");
                }
                if (before[owner] && !this.isBehind(owner)) {
                    this.left[owner] = this.server;
                    this.count("趕上");
                } else if (!before[owner] && this.isBehind(owner) && this.server - this.left[owner] <= 1) {
                    this.count("趕上之後馬上又落後");
                }
            }
        }

        final int[] left = {-100, -100, -100};

        void all() {
            for (int i = (this.even ? 300 : 100) + this.random.nextInt(200); i > 0; i--) {
                this.add();
            }
            for (int i = 0; i < 40; i++) {
                this.tick();
                if (this.random.nextInt(12) == 0) {
                    this.limit = this.random.nextInt(4) == 0 ? 0L : 2L + this.random.nextInt(20);
                    this.count("執行中改上限");
                }
                if (this.all.size() < this.most) {
                    for (int j = this.random.nextInt(3) == 0 ? this.random.nextInt(150) : this.random.nextInt(6); j > 0; j--) {
                        this.add();
                    }
                }
            }
            this.limit = 20L;
            for (int owner = 0; owner < 3; owner++) {
                this.cancelAll(owner);
            }
            this.tick();
            this.tick();
            assertEquals(0, this.behind.size());
            assertEquals(List.of(), this.scheduler.getPendingTasks());
        }
    }

    @Test
    void 每件工作的順序和時鐘都和Paper的規則相同() throws Exception {
        final int seeds = Integer.getInteger("lightcone.backlog.seeds", 1_000);
        final long first = Long.getLong("lightcone.backlog.first", 0L);
        final Map<String, Integer> seen = new TreeMap<>();
        final Map<String, Integer> wrong = new TreeMap<>();
        final List<String> examples = new ArrayList<>();
        final long tasks = onTickThread(() -> {
            long total = 0L;
            for (long seed = first; seed < first + seeds; seed++) {
                final Run run = new Run(seed);
                String problem = null;
                try {
                    run.all();
                } catch (final Wrong e) {
                    problem = e.getMessage();
                }
                if (problem == null && run.budget != null) {
                    problem = "時間：" + run.budget;
                }
                if (problem != null) {
                    wrong.merge(problem.substring(0, problem.indexOf('：')), 1, Integer::sum);
                    if (examples.size() < 5) {
                        examples.add("種子 " + seed + " 的 tick " + run.server + " " + problem);
                    }
                }
                run.seen.forEach((what, count) -> seen.merge(what, count, Integer::sum));
                total += run.all.size();
            }
            return total;
        });
        System.out.println("隨機比對：" + seeds + " 組，排了 " + tasks + " 件，" + seen + "，不符 " + wrong + " " + examples);
        assertEquals(Map.of(), wrong, () -> examples.toString());
        for (final String what : List.of("落後時自己排", "落後時別的外掛代排", "落後時背景排", "落後時事件排", "落後的外掛輪流", "提早做收件匣", "趕上之後馬上又落後", "提早做時取消自己", "提早做時取消別的", "執行中改上限", "取消整個外掛")) {
            assertTrue(seen.getOrDefault(what, 0) > 0, "沒有涵蓋：" + what);
        }
    }

    /** 每個 tick 的合計時間、每個外掛的計時器次數、最後一次落後在哪個 tick。 */
    private record Load(long[] ticks, int[] timers, int lastBehind) {
        long longest() {
            return Arrays.stream(this.ticks).max().orElseThrow();
        }
    }

    /**
     * 先有一次尖峰，之後每個 tick 新增固定的工作量，一部分是計時器自己的，一部分從別處排。
     *
     * @param perTick 所有外掛每個 tick 合計新增幾件，每件 0.1 毫秒
     */
    private Load load(final int limit, final int plugins, final int spike, final int perTick, final int timerTasks, final int ticks) throws Exception {
        final CraftScheduler scheduler = new CraftScheduler();
        final Field field = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
        field.setAccessible(true);
        final TaskBacklogs backlogs = (TaskBacklogs)field.get(scheduler);
        final Field map = TaskBacklogs.class.getDeclaredField("backlogs");
        map.setAccessible(true);
        final Map<?, ?> behind = (Map<?, ?>)map.get(backlogs);
        final long[] now = {0L};
        backlogs.clock = () -> now[0];
        backlogs.limitMillis = () -> limit;
        final Runnable work = () -> now[0] += MILLIS / 10L;
        final int[] timers = new int[plugins];
        final long[] spent = new long[ticks];
        final int[] last = {-1};
        return onTickThread(() -> {
            for (int i = 0; i < plugins; i++) {
                final int id = i;
                final Plugin owner = plugin("P" + i);
                scheduler.runTaskTimer(owner, () -> timers[id]++, 1L, 1L);
                for (int j = 0; j < timerTasks / plugins; j++) {
                    scheduler.runTaskTimer(owner, work, 1L, 1L);
                }
                for (int j = 0; j < spike; j++) {
                    scheduler.runTask(owner, work);
                }
            }
            for (int tick = 0; tick < ticks; tick++) {
                for (int j = 0; j < perTick - timerTasks / plugins * plugins; j++) {
                    scheduler.runTask(plugin("P" + j % plugins), work);
                }
                final long before = now[0];
                scheduler.mainThreadHeartbeat();
                spent[tick] = now[0] - before;
                if (!behind.isEmpty()) {
                    last[0] = tick;
                }
            }
            return new Load(spent, timers, last[0]);
        });
    }

    /** 新增量低於上限時一定追得上，計時器只在追趕期間少輪到，之後不再少。 */
    @Test
    void 新增量低於上限時一定追得上() throws Exception {
        final int limit = 25;
        final List<String> summary = new ArrayList<>();
        for (final int plugins : new int[] {1, 2, 4, 8}) {
            for (final int percent : new int[] {20, 45, 55, 60, 75, 90, 96}) {
                for (final int timerPercent : new int[] {0, 30, 70, 100}) {
                    final int perTick = limit * 10 * percent / 100;
                    final int spike = 1_000;
                    final int bound = spike * plugins / (limit * 10 - perTick) + 4;
                    final String what = plugins + " 個外掛，新增量是上限的 " + percent + "%，其中計時器占 " + timerPercent + "%";
                    final Load run = this.load(limit, plugins, spike, perTick, perTick * timerPercent / 100, bound + 100);
                    final Load longer = this.load(limit, plugins, spike, perTick, perTick * timerPercent / 100, bound + 1_100);
                    assertTrue(run.lastBehind >= 0 && run.lastBehind <= bound, what + "：到 tick " + run.lastBehind + " 還在落後，應該在 " + bound + " 之內");
                    assertEquals(run.lastBehind, longer.lastBehind, what);
                    for (int i = 0; i < plugins; i++) {
                        assertEquals(run.timers[i] + 1_000, longer.timers[i], what + "：趕上之後計時器少輪到");
                        assertTrue(run.timers[i] >= 100, what + "：計時器 " + run.timers[i]);
                    }
                    final long most = limit * MILLIS + MILLIS / 10L;
                    if (plugins == 1) { // 好幾個外掛時，不到 100 件的照樣當場做完
                        assertTrue(run.longest() <= most, what + "：最長的 tick " + run.longest());
                    }
                    assertTrue(run.longest() <= this.load(0, plugins, spike, perTick, perTick * timerPercent / 100, 20).longest() + MILLIS / 10L, what + "：比不限制更久");
                    if (percent == 60 && timerPercent == 0) {
                        summary.add(plugins + " 個外掛：" + run.lastBehind + "／" + bound);
                    }
                }
            }
        }
        System.out.println("追趕：新增量 60%，最後落後的 tick／保證的上限 " + summary);
    }

    /**
     * 平均低於上限、但有些 tick 單獨超過上限時，那個 tick 的工作要分兩個伺服器 tick 做，計時器每次會少輪到。次數不超過用滿上限的
     * tick 數，不會越欠越多件。
     */
    @Test
    void 新增量忽多忽少時計時器少輪到的次數不超過用滿的tick數() throws Exception {
        final List<String> summary = new ArrayList<>();
        for (final int[] pattern : new int[][] {{0, 300}, {150, 0, 300, 150}, {150, 150, 150, 150}, {0, 0, 0, 600}, {200, 300, 200, 200}}) {
            final CraftScheduler scheduler = new CraftScheduler();
            final Field field = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
            field.setAccessible(true);
            final TaskBacklogs backlogs = (TaskBacklogs)field.get(scheduler);
            final long[] now = {0L};
            backlogs.clock = () -> now[0];
            backlogs.limitMillis = () -> 250L;
            final int[] timer = {0};
            final int[] left = {0};
            final int[] full = {0};
            onTickThread(() -> {
                final Plugin owner = plugin("P");
                scheduler.runTaskTimer(owner, () -> timer[0]++, 1L, 1L);
                scheduler.mainThreadHeartbeat();
                for (int tick = 0; tick < 1_200; tick++) {
                    for (int i = 0; i < pattern[tick % pattern.length]; i++) {
                        left[0]++;
                        scheduler.runTask(owner, () -> {
                            now[0] += MILLIS;
                            left[0]--;
                        });
                    }
                    final long before = now[0];
                    scheduler.mainThreadHeartbeat();
                    if (now[0] - before >= 250L * MILLIS) {
                        full[0]++;
                    }
                }
                return null;
            });
            final int missed = 1_200 - timer[0];
            summary.add(Arrays.toString(pattern) + "：少 " + missed + " 次，用滿 " + full[0] + " 個 tick，剩 " + left[0] + " 件");
            assertTrue(missed <= full[0] + 1, summary.toString());
            assertTrue(left[0] <= 600, summary.toString());
        }
        System.out.println("忽多忽少（1,200 tick）：" + summary);
    }

    /** 單件很久的外掛不可以每個 tick 都拿走大部分時間。 */
    @Test
    void 落後的外掛平分時間() throws Exception {
        final CraftScheduler scheduler = new CraftScheduler();
        final Field field = CraftScheduler.class.getDeclaredField("lightcone$backlogs");
        field.setAccessible(true);
        final TaskBacklogs backlogs = (TaskBacklogs)field.get(scheduler);
        final long[] now = {0L};
        backlogs.clock = () -> now[0];
        backlogs.limitMillis = () -> 50L;
        final long[] spent = new long[6];
        final long[] costs = {40L * MILLIS, 40L * MILLIS, 70L * MILLIS, MILLIS / 2L, MILLIS / 2L, 0L};
        onTickThread(() -> {
            for (int i = 0; i < 6; i++) {
                final int id = i;
                for (int j = 0; j < 100; j++) {
                    scheduler.runTask(plugin("P" + i), () -> now[0] += MILLIS / 2L);
                }
                for (int j = 0; j < 5_000; j++) {
                    scheduler.runTask(plugin("P" + i), () -> {
                        now[0] += costs[id];
                        spent[id] += costs[id];
                    });
                }
            }
            for (int tick = 0; tick < 200; tick++) {
                final long before = now[0];
                scheduler.mainThreadHeartbeat();
                assertTrue(now[0] - before < 120L * MILLIS);
            }
            return null;
        });
        for (int i = 0; i < 5; i++) {
            for (int j = 0; j < i; j++) {
                assertTrue(Math.abs(spent[i] - spent[j]) <= 71L * MILLIS, Arrays.toString(spent));
            }
        }
    }

    /** 新增量比上限多時追不上，但每個 tick 仍有上限，計時器仍會輪到。 */
    @Test
    void 新增量超過上限時計時器仍會輪到() throws Exception {
        for (final int plugins : new int[] {1, 4}) {
            final Load run = this.load(25, plugins, 500, 300, 0, 2_000);
            assertTrue(run.longest() <= 25L * MILLIS + MILLIS / 10L);
            for (final int timer : run.timers) {
                assertTrue(timer >= 10, "計時器 " + timer);
            }
        }
    }

    private static final class Wrong extends RuntimeException {
        Wrong(final String message) {
            super(message);
        }
    }
}
