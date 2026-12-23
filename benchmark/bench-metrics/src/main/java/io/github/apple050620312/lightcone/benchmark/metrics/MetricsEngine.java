package io.github.apple050620312.lightcone.benchmark.metrics;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * 控制協定的狀態機與取樣排程。
 *
 * <p>所有狀態都屬於取樣執行緒。其他執行緒只能透過 {@link #ready}、{@link #submit} 把工作放進佇列，
 * 所以伺服器卡住時仍然能準時取樣與回覆。</p>
 */
public final class MetricsEngine {

    static final long SNAPSHOT_NANOS = TimeUnit.MILLISECONDS.toNanos(500L);
    /** 邊界取樣後等多久才彙整，讓剛結束的 tick 寫進緩衝。 */
    static final long SETTLE_NANOS = TimeUnit.MILLISECONDS.toNanos(20L);
    private static final long FLUSH_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(20L);
    private static final long MIN_LEAD_MS = 500L;
    private static final int MAX_MESSAGE_CHARS = 500;

    enum State { BOOT, READY, WATCHING, MEASURING, IDLE, CLOSING, CLOSED, FAILED }

    private enum Mode { IDLE, WATCH, MEASURE }

    private final RunClock clock;
    private final Path runDirectory;
    private final String pluginVersion;
    private final PlayerRegistry registry;
    private final TickLog tickLog;
    private final EventSink sink;
    private final int writerCapacity;
    private final Queue<Runnable> inbox = new ConcurrentLinkedQueue<>();
    private final Set<Integer> measuredSteps = new HashSet<>();

    private volatile State state = State.BOOT;
    private volatile boolean stopped;
    private Thread thread;
    private Runnable onClosed = () -> { };

    private ScenarioFile scenario;
    private WindowAggregator aggregator;
    private RowWriter writer;
    private int lastSeq;
    private int pendingSeq;

    private Mode mode = Mode.IDLE;
    private int step;
    private long firstSnapshotNanos;
    private long snapshotsPerWindow;
    private long nextSnapshot;
    private int windows;
    private int windowsClosed;
    private int windowsSettled;
    private boolean settling;
    private long settleNanos;
    private long idleDrainNanos;
    private long overflowBefore;
    private long unattributedBefore;
    private long clippedTicks;
    private long playerLines;
    private long regionLines;

    private CompletableFuture<Void> flush;
    private long flushDeadlineNanos;
    private Consumer<Throwable> afterFlush;

    public MetricsEngine(final RunClock clock, final Path runDirectory, final String pluginVersion,
                         final PlayerRegistry registry, final TickLog tickLog, final EventSink sink) {
        this(clock, runDirectory, pluginVersion, registry, tickLog, sink, RowWriter.DEFAULT_CAPACITY);
    }

    MetricsEngine(final RunClock clock, final Path runDirectory, final String pluginVersion,
                  final PlayerRegistry registry, final TickLog tickLog, final EventSink sink,
                  final int writerCapacity) {
        this.clock = clock;
        this.runDirectory = runDirectory;
        this.pluginVersion = pluginVersion;
        this.registry = registry;
        this.tickLog = tickLog;
        this.sink = sink;
        this.writerCapacity = writerCapacity;
        this.idleDrainNanos = clock.nanos();
    }

    /** @param afterClose {@code close} 完成後在取樣執行緒執行一次 */
    public void start(final Runnable afterClose) {
        this.onClosed = afterClose;
        this.thread = new Thread(this::run, "bench-metrics-sampler");
        this.thread.setDaemon(true);
        this.thread.setPriority(Thread.MAX_PRIORITY);
        this.thread.start();
    }

    private void run() {
        while (!this.stopped) {
            final long wait = this.advance() - this.clock.nanos();
            if (wait > 0L && this.inbox.isEmpty()) {
                LockSupport.parkNanos(this, wait);
            }
        }
    }

    // ---------------------------------------------------------------- 其他執行緒的入口

    /** 伺服器完成啟動。{@code source} 已經通過自我檢查。 */
    public void ready(final RegionSource source, final List<String> worlds) {
        this.post(() -> this.handleReady(source, worlds));
    }

    /** 啟動時就無法取得 region 資料。 */
    public void regionSourceFailed(final String reason) {
        this.post(() -> this.fail("region_source_failed", reason));
    }

    public void submit(final String[] arguments) {
        final String[] copy = arguments.clone();
        this.post(() -> this.handle(copy));
    }

    /** 伺服器關閉而 runner 沒有先送 {@code close} 時，盡量把已經彙整的資料寫完。 */
    public void shutdown() {
        this.post(() -> {
            if (this.state != State.CLOSED && this.state != State.CLOSING) {
                this.stopWindows();
                this.abortPending("伺服器正在關閉");
                this.state = State.CLOSING;
                this.flushThen(true, error -> this.finishClose());
            }
        });
        try {
            if (this.thread != null) {
                this.thread.join(TimeUnit.SECONDS.toMillis(5L));
            }
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        this.stopped = true;
    }

    private void post(final Runnable task) {
        this.inbox.add(task);
        LockSupport.unpark(this.thread);
    }

    State state() {
        return this.state;
    }

    // ---------------------------------------------------------------- 主迴圈

    /** 執行所有到期的工作，回傳下一次需要執行的時間。 */
    long advance() {
        for (Runnable task; (task = this.inbox.poll()) != null;) {
            this.guard(task);
        }
        this.guard(this::checkFlush);
        this.guard(this::runDueSnapshots);
        if (!this.settling && (this.mode == Mode.IDLE || this.nextSnapshot == 0L)
            && this.clock.nanos() - this.idleDrainNanos >= 0L) {
            // 沒有量測時也照常清空，負擔固定，緩衝也不會滿
            this.tickLog.drain((key, endNanos, durationNanos) -> { });
            this.idleDrainNanos = this.clock.nanos() + SNAPSHOT_NANOS;
        }
        return this.nextDue();
    }

    private void guard(final Runnable task) {
        try {
            task.run();
        } catch (final RuntimeException | Error e) {
            this.fail("internal", String.valueOf(e));
        }
    }

    private long nextDue() {
        final long now = this.clock.nanos();
        long wait = SNAPSHOT_NANOS;
        if (this.mode != Mode.IDLE && !this.allSnapshotsTaken()) {
            wait = Math.min(wait, this.dueOf(this.nextSnapshot) - now);
        }
        if (this.settling) {
            wait = Math.min(wait, this.settleNanos - now);
        }
        if (this.flush != null) {
            wait = Math.min(wait, TimeUnit.MILLISECONDS.toNanos(50L));
        }
        return now + Math.max(0L, wait);
    }

    private long dueOf(final long snapshot) {
        return this.firstSnapshotNanos + snapshot * SNAPSHOT_NANOS;
    }

    private boolean allSnapshotsTaken() {
        return this.mode == Mode.MEASURE && this.windowsClosed == this.windows;
    }

    private void runDueSnapshots() {
        while (this.mode != Mode.IDLE) {
            final long now = this.clock.nanos();
            final boolean snapshotDue = !this.allSnapshotsTaken() && now - this.dueOf(this.nextSnapshot) >= 0L;
            if (this.settling && (snapshotDue || now - this.settleNanos >= 0L)) {
                this.settleWindow();
                continue;
            }
            if (!snapshotDue) {
                return;
            }
            final long current = this.nextSnapshot;
            try {
                if (current == 0L) {
                    this.beginWindows();
                } else if (current % this.snapshotsPerWindow == 0L) {
                    this.aggregator.boundary();
                    ++this.windowsClosed;
                    this.settling = true;
                    this.settleNanos = this.clock.nanos() + SETTLE_NANOS;
                } else {
                    this.aggregator.poll();
                }
            } catch (final RegionSourceException e) {
                this.fail("region_source_failed", e.getMessage());
                return;
            }
            // 取樣執行緒若落後，可以略過格內的快照，但每一格的邊界都要取
            final long nextBoundary = (current / this.snapshotsPerWindow + 1L) * this.snapshotsPerWindow;
            final long latest = (this.clock.nanos() - this.firstSnapshotNanos) / SNAPSHOT_NANOS;
            this.nextSnapshot = Math.min(Math.max(current + 1L, latest), nextBoundary);
        }
    }

    private void beginWindows() {
        this.aggregator.begin();
        this.overflowBefore = this.tickLog.overflow();
        this.unattributedBefore = this.tickLog.unattributed();
        this.clippedTicks = 0L;
    }

    private void settleWindow() {
        this.settling = false;
        final WindowResult result = this.aggregator.settle();
        final int index = this.windowsSettled++;
        this.clippedTicks += result.clippedTicks();
        if (this.tickLog.overflow() != this.overflowBefore) {
            this.fail("internal", "tick 緩衝已滿，有 " + (this.tickLog.overflow() - this.overflowBefore) + " 個 tick 沒有記到");
        } else if (this.tickLog.unattributed() != this.unattributedBefore) {
            this.fail("region_source_failed", "有 tick 找不到所屬的 region，可能是啟動後才建立的世界");
        } else if (result.problem() != null) {
            this.fail("region_source_failed", result.problem());
        } else if (this.mode == Mode.WATCH) {
            this.emitSample(index, result);
        } else {
            this.write(index, result);
        }
    }

    // ---------------------------------------------------------------- 指令

    private void handleReady(final RegionSource source, final List<String> worlds) {
        if (this.state != State.BOOT) {
            return;
        }
        try {
            this.scenario = ScenarioFile.load(this.runDirectory);
        } catch (final IOException e) {
            this.fail("scenario_mismatch", String.valueOf(e.getMessage()));
            return;
        }
        try {
            this.writer = new RowWriter(this.runDirectory, this.writerCapacity);
        } catch (final IOException e) {
            this.fail("io_error", String.valueOf(e));
            return;
        }
        this.writer.start();
        this.aggregator = new WindowAggregator(source, this.registry, this.tickLog, this.clock::nanos);
        this.state = State.READY;
        this.emit(this.newEvent("ready").string("pluginVersion", this.pluginVersion)
            .string("regionSource", source.kind()).strings("worlds", worlds));
    }

    private void handle(final String[] arguments) {
        final Command command;
        try {
            command = Command.parse(arguments);
        } catch (final Command.BadRequest e) {
            final int seq = Command.guessSeq(String.join(" ", arguments), this.lastSeq + 1);
            this.lastSeq = Math.max(this.lastSeq, seq);
            this.error(seq, "bad_request", e.getMessage(), true);
            return;
        }
        if (command.seq() <= this.lastSeq) {
            this.error(command.seq(), "bad_request", "seq 必須大於 " + this.lastSeq, true);
            return;
        }
        this.lastSeq = command.seq();
        switch (command) {
            case Command.Close close -> this.close(close);
            case Command other when this.pendingSeq != 0 -> this.error(other.seq(), "busy", "前一個指令還沒結束", true);
            case Command.Watch watch -> this.watch(watch);
            case Command.Measure measure -> this.measure(measure);
        }
    }

    private void watch(final Command.Watch watch) {
        if (this.state != State.READY && this.state != State.WATCHING && this.state != State.IDLE) {
            this.badState(watch.seq());
            return;
        }
        if (watch.step() >= this.scenario.steps()) {
            this.error(watch.seq(), "scenario_mismatch", "scenario.json 沒有 step " + watch.step(), true);
            return;
        }
        this.pendingSeq = watch.seq();
        this.schedule(Mode.WATCH, watch.step(), this.clock.nanos(), TimeUnit.SECONDS.toNanos(watch.windowSeconds()), 0);
        this.runDueSnapshots();
        if (this.state == State.FAILED) {
            return;
        }
        this.state = State.WATCHING;
        this.pendingSeq = 0;
        this.emit(this.newEvent("watching").number("seq", watch.seq()).number("step", watch.step()));
    }

    private void measure(final Command.Measure measure) {
        if (this.state != State.WATCHING) {
            this.badState(measure.seq());
            return;
        }
        if (measure.step() != this.step || this.measuredSteps.contains(measure.step())) {
            this.error(measure.seq(), "bad_request", "只能量測目前 watch 而且還沒量過的 step " + this.step, true);
            return;
        }
        if (measure.buckets() != this.scenario.buckets()) {
            this.error(measure.seq(), "scenario_mismatch", "buckets 應為 " + this.scenario.buckets(), true);
            return;
        }
        final long lead = measure.startT() - this.clock.toT(this.clock.nanos());
        if (lead < MIN_LEAD_MS) {
            this.error(measure.seq(), "start_in_past", "距離開始只有 " + lead + " 毫秒", true);
            return;
        }
        this.measuredSteps.add(measure.step());
        this.pendingSeq = measure.seq();
        this.playerLines = 0L;
        this.regionLines = 0L;
        this.schedule(Mode.MEASURE, measure.step(), this.clock.toNanos(measure.startT()),
            TimeUnit.MILLISECONDS.toNanos(Command.BUCKET_MS), measure.buckets());
        this.state = State.MEASURING;
        this.emit(this.newEvent("measuring").number("seq", measure.seq()).number("step", measure.step()));
    }

    private void close(final Command.Close close) {
        if (this.state == State.BOOT || this.state == State.CLOSED || this.state == State.CLOSING) {
            this.badState(close.seq());
            return;
        }
        this.stopWindows();
        this.abortPending("被 close 中斷");
        this.pendingSeq = close.seq();
        this.state = State.CLOSING;
        this.flushThen(true, error -> {
            if (error == null || this.writer.failure() != null) {
                // 寫檔失敗已經在當時回報過，或由下面的警告說明
                this.pendingSeq = 0;
                if (error != null) {
                    this.sink.warn("關閉時發現寫檔失敗：" + error);
                }
                this.emit(this.newEvent("closed").number("seq", close.seq()));
                this.finishClose();
            } else {
                this.fail("io_error", String.valueOf(error));
            }
        });
    }

    private void finishClose() {
        this.state = State.CLOSED;
        this.stopped = true;
        this.onClosed.run();
    }

    // ---------------------------------------------------------------- 格的開始、結束與寫出

    private void schedule(final Mode newMode, final int newStep, final long startNanos, final long windowNanos,
                          final int windowCount) {
        this.stopWindows();
        this.mode = newMode;
        this.step = newStep;
        this.firstSnapshotNanos = startNanos;
        this.snapshotsPerWindow = windowNanos / SNAPSHOT_NANOS;
        this.windows = windowCount;
    }

    private void stopWindows() {
        this.mode = Mode.IDLE;
        this.nextSnapshot = 0L;
        this.windowsClosed = 0;
        this.windowsSettled = 0;
        this.settling = false;
        this.idleDrainNanos = this.clock.nanos();
        if (this.aggregator != null) {
            this.aggregator.end();
        }
    }

    private void emitSample(final int window, final WindowResult result) {
        long regionCount = 0L;
        long chunks = 0L;
        long worst = -1L;
        for (final RegionRow row : result.regions()) {
            if (!row.isGone()) {
                ++regionCount;
                chunks += row.chunks();
            }
            if (row.players() > 0 && row.samples().length > 0) {
                worst = Math.max(worst, RegionRow.percentile(row.sortedSamples(), 50));
            }
        }
        this.emit(this.newEvent("sample").number("step", this.step).number("window", window)
            .number("regionCount", regionCount).number("chunks", chunks)
            .raw("msptMedianMax", worst < 0L ? "null" : String.valueOf(worst / 1.0E6)));
    }

    private void write(final int bucket, final WindowResult result) {
        if (this.writer.failure() != null) {
            this.fail("io_error", String.valueOf(this.writer.failure()));
            return;
        }
        if (!this.writer.offer(new RowWriter.Batch(this.clock.toT(result.endNanos()), this.step, bucket, result))) {
            this.fail("io_error", "寫出佇列已滿，磁碟跟不上");
            return;
        }
        this.playerLines += result.players().size();
        this.regionLines += result.regions().size();
        if (this.windowsSettled < this.windows) {
            return;
        }
        final int seq = this.pendingSeq;
        final long clipped = this.clippedTicks;
        this.stopWindows();
        this.flushThen(false, error -> {
            if (error != null) {
                this.fail("io_error", String.valueOf(error));
                return;
            }
            if (clipped > 0L) {
                this.sink.warn("step " + this.step + " 有 " + clipped
                    + " 個 tick 結束在 region 第一次快照之前或最後一次快照之後，依契約沒有列入");
            }
            this.pendingSeq = 0;
            this.state = State.IDLE;
            this.emit(this.newEvent("measured").number("seq", seq).number("step", this.step)
                .raw("lines", "{\"players\":" + this.playerLines + ",\"regions\":" + this.regionLines + "}"));
        });
    }

    private void flushThen(final boolean closeFiles, final Consumer<Throwable> next) {
        if (this.writer == null) {
            this.flush = CompletableFuture.completedFuture(null);
        } else {
            this.flush = this.writer.sync(closeFiles);
        }
        this.afterFlush = next;
        this.flushDeadlineNanos = this.clock.nanos() + FLUSH_TIMEOUT_NANOS;
        this.flush.whenComplete((nothing, error) -> LockSupport.unpark(this.thread));
        this.checkFlush();
    }

    private void checkFlush() {
        final CompletableFuture<Void> current = this.flush;
        if (current == null) {
            return;
        }
        final Throwable error;
        if (current.isDone()) {
            error = current.isCompletedExceptionally() ? current.exceptionNow() : null;
        } else if (this.clock.nanos() - this.flushDeadlineNanos >= 0L) {
            error = new IOException("等待寫入磁碟逾時");
        } else {
            return;
        }
        this.flush = null;
        this.afterFlush.accept(error);
    }

    // ---------------------------------------------------------------- 錯誤與事件

    private void badState(final int seq) {
        this.error(seq, "bad_state", "目前狀態是 " + this.state, true);
    }

    private void abortPending(final String reason) {
        this.flush = null;
        if (this.pendingSeq != 0) {
            final int seq = this.pendingSeq;
            this.pendingSeq = 0;
            this.error(seq, "aborted", reason, true);
        }
    }

    /** 無法繼續：有未完成的指令就用 {@code error} 結束它，否則送 {@code fatal}。 */
    private void fail(final String code, final String message) {
        this.stopWindows();
        this.flush = null;
        final int seq = this.pendingSeq;
        this.pendingSeq = 0;
        this.state = State.FAILED;
        if (seq != 0) {
            this.error(seq, code, message, false);
        } else {
            this.emit(this.newEvent("fatal").string("code", code).string("message", shorten(message)));
        }
    }

    private void error(final int seq, final String code, final String message, final boolean recoverable) {
        this.emit(this.newEvent("error").number("seq", seq).string("code", code).string("message", shorten(message))
            .bool("recoverable", recoverable));
    }

    private static String shorten(final String message) {
        return message.length() <= MAX_MESSAGE_CHARS ? message : message.substring(0, MAX_MESSAGE_CHARS);
    }

    private JsonText newEvent(final String name) {
        return new JsonText(new StringBuilder(256)).string("src", "metrics").string("event", name)
            .number("t", this.clock.toT(this.clock.nanos()));
    }

    private void emit(final JsonText json) {
        this.sink.event(json.end().toString());
    }
}
