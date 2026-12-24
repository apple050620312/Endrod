package lightcone.plugin;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import lightcone.config.LightConeConfig;
import org.bukkit.craftbukkit.scheduler.CraftTask;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 同步工作太多的外掛。背景執行緒用 {@code runTask} 送件時會排進正在執行的 tick，送得和做得一樣快，這個 tick 就不會結束；工作
 * 期間其他區域全部停住，所有玩家都會斷線。所以一個 tick 的同步工作合計太久時，工作很多的外掛開始落後：剩下的搬到它自己的佇列，
 * 之後每個 tick 做一部分。那段時間其他區域仍要停住，只是每次都有上限。
 *
 * <p>每個落後的外掛有自己的時鐘，停在開始落後的 tick，到期的工作全部做完才前進。
 * <ul>
 * <li>它自己的同步工作在執行時排的，從自己的時鐘算起，和 Paper 相同。
 * <li>從事件、其他執行緒或其他外掛排的先放進收件匣，當作在那個 tick 剛結束時排的。算進同一個 tick 的話，只要一直有新工作，它就不
 * 會結束，計時器也永遠輪不到。
 * <li>做完時，剩下的工作一起平移，接回伺服器的時鐘。
 * </ul>
 * 所以對它來說只是某些 tick 特別長，自己的工作順序與計時器間隔和 Paper 相同。不同外掛之間的先後可能改變，這段期間它也會照常收到事件，
 * 非同步排程仍照伺服器的 tick 進行。
 */
public final class TaskBacklogs {

    private static final Logger LOGGER = LoggerFactory.getLogger(TaskBacklogs.class);
    private static final long REPORT_NANOS = TimeUnit.SECONDS.toNanos(30L);
    /** 這個 tick 有這麼多件才會落後。只有幾件很久的工作通常是啟動時的初始化，別的外掛可能等著它做完。 */
    private static final int MIN_TASKS = 100;
    /** 比上次多這麼多件才建議調高上限，少量的起伏是正常的。 */
    private static final int GROWING_TASKS = 1_000;
    /** 送件的執行緒可能停在讀到 tick 與加入佇列之間，換算時鐘的紀錄多留這麼多 tick。 */
    private static final int KEEP_CLOCK_TICKS = 200;

    /** 修改 {@link CraftTask} 預定執行的 tick。 */
    @FunctionalInterface
    public interface Mover {
        void move(CraftTask task, long ticks);
    }

    /** 一個落後的外掛。 */
    private static final class Backlog {
        final PriorityQueue<CraftTask> tasks;
        /** 這段期間從別處排的工作。 */
        final PriorityQueue<CraftTask> inbox;
        /** 它自己的時鐘。 */
        int tick;
        /**
         * 上一個 tick 做完後還有時間，先做收件匣裡已經到期的，它們本來就排在這個 tick 的最前面。不先做的話剩下的時間浪費掉，新工作
         * 又疊在一起，永遠追不上。其他工作等伺服器的下一個 tick：外掛常用延遲 1 tick 等世界處理完，兩個 tick 不可以在同一次做完。
         */
        boolean early;
        /** 關閉伺服器時已經把收件匣接到後面。 */
        boolean emptied;
        /** 落後以來用掉的時間。每個 tick 重新算的話，單件很久的外掛每次都會拿走大部分時間。 */
        long used;

        Backlog(final Comparator<? super CraftTask> order, final int tick, final long used) {
            this.tasks = new PriorityQueue<>(order);
            this.inbox = new PriorityQueue<>(order);
            this.tick = tick;
            this.used = used;
        }

        /** 目前可以做到預定在哪一個 tick 的工作。 */
        int due() {
            return this.early ? this.tick - 1 : this.tick;
        }

        void emptyInbox() {
            this.tasks.addAll(this.inbox);
            this.inbox.clear();
        }

        int size() {
            return this.tasks.size() + this.inbox.size();
        }
    }

    private record Report(long nanos, int tasks) {}

    private final Comparator<? super CraftTask> order;
    private final ToLongFunction<CraftTask> nextRun;
    private final Mover mover;
    /** 測試時換成假的時鐘與上限。 */
    LongSupplier clock = System::nanoTime;
    LongSupplier limitMillis = () -> LightConeConfig.get().plugins.syncTaskLimitMillis();

    private final Map<Plugin, Backlog> backlogs = new HashMap<>();
    /** 趕上的外掛，它的時鐘接到伺服器的哪一個 tick。更早送出的工作都從這個 tick 算起。 */
    private final Map<Plugin, Integer> resumedAt = new HashMap<>();
    /** 沒有落後的外掛在這個 tick 做了幾件。 */
    private final Map<Plugin, Integer> done = new HashMap<>();
    private final Map<String, Report> lastReports = new HashMap<>();
    private long limit;
    /** 這個 tick 全部同步工作用掉的時間。 */
    private long used;
    private boolean full;
    private boolean servedBacklog;
    private long started;
    private boolean finishing;
    private long finishUntil;
    /** 落後的外掛共有幾件工作在等。只有這個欄位可以在別的執行緒讀，做到一半的 tick 不會更新。 */
    private volatile int waiting;

    public TaskBacklogs(final Comparator<? super CraftTask> order, final ToLongFunction<CraftTask> nextRun, final Mover mover) {
        this.order = order;
        this.nextRun = nextRun;
        this.mover = mover;
    }

    public void startTick(final int tick) {
        this.limit = TimeUnit.MILLISECONDS.toNanos(this.limitMillis.getAsLong());
        this.used = 0L;
        this.full = false;
        this.servedBacklog = false;
        this.done.clear();
        if (!this.resumedAt.isEmpty()) {
            this.resumedAt.values().removeIf(resumed -> tick - resumed > KEEP_CLOCK_TICKS);
        }
        for (final Backlog backlog : this.backlogs.values()) {
            backlog.early = false;
        }
    }

    private Backlog of(final Plugin owner) {
        return this.backlogs.isEmpty() ? null : this.backlogs.get(owner);
    }

    /** 這個外掛的時鐘。 */
    public int tickOf(final Plugin owner, final int tick) {
        final Backlog backlog = this.of(owner);
        return backlog == null ? tick : backlog.tick;
    }

    /**
     * 加入剛排的工作。
     *
     * @param submitted 排的時候讀到的伺服器 tick，預定執行的 tick 是從它算起。在這裡才換成外掛自己的時鐘，因為工作可能是別的
     *     執行緒排的，當時不知道外掛是否落後
     * @param own 是不是這個外掛自己的同步工作在執行時排的
     */
    public void submit(final CraftTask task, final int submitted, final boolean own, final Queue<CraftTask> pending) {
        final Backlog backlog = this.of(task.getOwner());
        if (backlog != null) {
            this.mover.move(task, backlog.tick - submitted);
            (own ? backlog.tasks : backlog.inbox).add(task);
            return;
        }
        final Integer resumed = this.resumedAt.isEmpty() ? null : this.resumedAt.get(task.getOwner());
        if (resumed != null && submitted < resumed) {
            this.mover.move(task, resumed - submitted);
        }
        pending.add(task);
    }

    /** 放回這個 tick 執行過的重複工作，下次執行的 tick 已經用 {@link #tickOf} 算好。 */
    public void repeat(final CraftTask task, final Queue<CraftTask> pending) {
        final Backlog backlog = this.of(task.getOwner());
        (backlog == null ? pending : backlog.tasks).add(task);
    }

    /** 下一件工作在哪個佇列；這個 tick 沒有可以做的工作時是 null。 */
    public Queue<CraftTask> next(final Queue<CraftTask> pending, final int tick) {
        if (this.finishing) {
            return this.nextToFinish();
        }
        if (!this.servedBacklog && !this.full && !this.backlogs.isEmpty()) {
            final Queue<CraftTask> tasks = this.nextBacklog(); // 其他外掛一直把時間用完時，落後的也至少做一件
            if (tasks != null) {
                return tasks;
            }
        }
        if (this.isReady(pending, tick)) {
            return pending;
        }
        return this.backlogs.isEmpty() || this.isFull() ? null : this.nextBacklog();
    }

    private boolean isFull() {
        return this.limit != 0L && this.used >= this.limit;
    }

    /** 落後的外掛輪流，每次選用掉時間最少的。 */
    private Queue<CraftTask> nextBacklog() {
        Backlog best = null;
        for (final Backlog backlog : this.backlogs.values()) {
            if ((this.isReady(backlog.tasks, backlog.due()) || !backlog.early && this.isReady(backlog.inbox, backlog.tick))
                && (best == null || backlog.used < best.used)) {
                best = backlog;
            }
        }
        if (best == null) {
            return null;
        }
        if (!this.isReady(best.tasks, best.due())) {
            best.tick++;
            best.early = true;
            best.emptyInbox();
        }
        return best.tasks;
    }

    private Queue<CraftTask> nextToFinish() {
        if (this.clock.getAsLong() - this.finishUntil >= 0L) {
            return null;
        }
        for (final Backlog backlog : this.backlogs.values()) {
            if (this.isReady(backlog.tasks, backlog.tick)) {
                return backlog.tasks;
            }
            if (!backlog.emptied) {
                // 關閉伺服器後不會再有下一個 tick，已經排好的在這裡接著做，之後才排的不做
                backlog.emptied = true;
                backlog.emptyInbox();
                if (this.isReady(backlog.tasks, backlog.tick)) {
                    return backlog.tasks;
                }
            }
        }
        return null;
    }

    private boolean isReady(final Queue<CraftTask> tasks, final int tick) {
        final CraftTask first = tasks.peek();
        return first != null && this.nextRun.applyAsLong(first) <= tick;
    }

    /** 開始做一件工作之前呼叫。 */
    public void begin() {
        this.started = this.clock.getAsLong();
    }

    /** 做完一件工作之後呼叫。 */
    public void end(final Plugin owner, final Queue<CraftTask> pending, final int tick) {
        if (this.finishing || this.limit == 0L) {
            return;
        }
        final long nanos = this.clock.getAsLong() - this.started;
        this.used += nanos;
        final Backlog backlog = this.of(owner);
        final int count = backlog == null ? this.done.merge(owner, 1, Integer::sum) : 0;
        if (backlog != null) {
            backlog.used += Math.max(1L, nanos);
            this.servedBacklog = true;
        }
        if (!this.isFull()) {
            return;
        }
        if (!this.full) {
            this.full = true;
            this.fallBehind(this.findBusy(pending, tick), pending, tick);
        } else if (count >= MIN_TASKS) {
            this.fallBehind(Set.of(owner), pending, tick);
        }
    }

    /** 這個 tick 的件數夠多的外掛，包含還沒做的。 */
    private Set<Plugin> findBusy(final Queue<CraftTask> pending, final int tick) {
        final Map<Plugin, Integer> total = new HashMap<>(this.done);
        for (final CraftTask task : pending) {
            if (this.nextRun.applyAsLong(task) <= tick) {
                total.merge(task.getOwner(), 1, Integer::sum);
            }
        }
        final Set<Plugin> busy = new HashSet<>();
        total.forEach((owner, tasks) -> {
            if (tasks >= MIN_TASKS) {
                busy.add(owner);
            }
        });
        return busy;
    }

    private void fallBehind(final Set<Plugin> owners, final Queue<CraftTask> pending, final int tick) {
        if (owners.isEmpty()) {
            return;
        }
        final long least = this.backlogs.values().stream().mapToLong(backlog -> backlog.used).min().orElse(0L);
        for (final Plugin owner : owners) {
            this.backlogs.put(owner, new Backlog(this.order, tick, least));
        }
        pending.removeIf(task -> {
            final Backlog backlog = this.backlogs.get(task.getOwner());
            return backlog != null && backlog.tasks.add(task);
        });
        this.count();
    }

    private void count() {
        int tasks = 0;
        for (final Backlog backlog : this.backlogs.values()) {
            tasks += backlog.size();
        }
        this.waiting = tasks;
    }

    /** 做完到期工作的外掛接回伺服器的時鐘。 */
    public void endTick(final Queue<CraftTask> pending, final int tick) {
        if (this.backlogs.isEmpty()) {
            return;
        }
        for (final Iterator<Map.Entry<Plugin, Backlog>> entries = this.backlogs.entrySet().iterator(); entries.hasNext(); ) {
            final Map.Entry<Plugin, Backlog> entry = entries.next();
            final Backlog backlog = entry.getValue();
            if (!this.isReady(backlog.tasks, backlog.due())) {
                // 提早開始的 tick 還沒做完，剩下的在伺服器的下一個 tick 做
                final int resumed = backlog.early ? tick + 1 : tick;
                backlog.emptyInbox();
                for (final CraftTask task : backlog.tasks) {
                    this.mover.move(task, resumed - backlog.tick);
                    pending.add(task);
                }
                this.resumedAt.put(entry.getKey(), resumed);
                entries.remove();
            } else if (!this.finishing) {
                this.report(entry.getKey().getName(), backlog.size());
            }
        }
        this.count();
    }

    private void report(final String plugin, final int tasks) {
        final long now = this.clock.getAsLong();
        final Report last = this.lastReports.get(plugin);
        if (last != null && now - last.nanos < REPORT_NANOS) {
            return;
        }
        this.lastReports.put(plugin, new Report(now, tasks));
        if (last == null || now - last.nanos >= 4L * REPORT_NANOS) {
            LOGGER.warn("外掛 {} 的同步工作太多，還有 {} 件延後到之後的 tick 執行", plugin, tasks);
            return;
        }
        final long seconds = TimeUnit.NANOSECONDS.toSeconds(now - last.nanos);
        if (tasks - last.tasks >= GROWING_TASKS) {
            LOGGER.warn("外掛 {} 還有 {} 件同步工作延後，比 {} 秒前多 {} 件。一直增加時，請調高 plugins.sync-task-limit-millis 或設成 0", plugin, tasks, seconds, tasks - last.tasks);
        } else {
            LOGGER.warn("外掛 {} 還有 {} 件同步工作延後，{} 秒前是 {} 件", plugin, tasks, seconds, last.tasks);
        }
    }

    /** 關閉伺服器：把落後的那個 tick 做完，再做這段期間從別處排、已經到期的，最多 {@code nanos}。其他工作和平常關閉伺服器一樣不做。 */
    public void startFinishing(final long nanos) {
        this.finishing = true;
        this.finishUntil = this.clock.getAsLong() + nanos;
        for (final Backlog backlog : this.backlogs.values()) {
            backlog.early = false;
        }
    }

    public void endFinishing() {
        this.finishing = false;
        for (final Map.Entry<Plugin, Backlog> entry : this.backlogs.entrySet()) {
            final Backlog backlog = entry.getValue();
            final long left = Stream.concat(backlog.tasks.stream(), backlog.inbox.stream()).filter(task -> this.nextRun.applyAsLong(task) <= backlog.tick).count();
            LOGGER.warn("關閉伺服器的時限到了，外掛 {} 延後的工作還有 {} 件沒有執行", entry.getKey().getName(), left);
        }
    }

    /** 關閉伺服器時執行 tick 的執行緒沒有停下來：它醒來後會繼續使用佇列，不可以同時補做。 */
    public void skipFinishing() {
        if (this.waiting != 0) {
            LOGGER.warn("全域 tick 沒有停下來，外掛延後的同步工作約有 {} 件不會補做", this.waiting);
        }
    }

    public boolean anyMatch(final Predicate<Iterable<CraftTask>> check) {
        for (final Backlog backlog : this.backlogs.values()) {
            if (check.test(backlog.tasks) || check.test(backlog.inbox)) {
                return true;
            }
        }
        return false;
    }

    public void forEach(final Consumer<Iterable<CraftTask>> check) {
        for (final Backlog backlog : this.backlogs.values()) {
            check.accept(backlog.tasks);
            check.accept(backlog.inbox);
        }
    }
}
