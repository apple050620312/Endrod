package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 控制協定的狀態機。所有狀態都只在呼叫 {@link #run()} 的執行緒上改變。 */
final class Coordinator implements EventLoop.Listener {
    enum State { READY, JOINING, JOINED, PATH_PENDING, MEASURING, LEAVING, LEFT, QUITTING, EXITED, FAILED }

    static final int EXIT_OK = 0;
    static final int EXIT_FATAL = 2;

    private static final int MIN_LEAD_MS = 500;
    private static final int DETAIL_LIMIT = 200;
    private static final int MESSAGE_LIMIT = 500;
    /** 比契約的逾時略短，讓錯誤能在 runner 放棄之前送達。 */
    private static final long REPLY_MARGIN_MS = 3000;

    private final Clock clock;
    private final Consumer<String> events;
    private final Writer log;
    private final BlockingQueue<Runnable> inbox = new LinkedBlockingQueue<>();
    private List<EventLoop> loops = List.of();

    private State state = State.READY;
    private int lastSeq;
    private Command pending;
    private long deadline = Long.MAX_VALUE;
    private boolean fatal;

    private int botCount;
    private int joinedCount;
    private int acknowledged;
    private int closedCount;

    private List<EventLoop.Sample>[] samples;
    private int[] reports;
    private int nextBucket;
    private long lines;
    private long[] moves;
    private double[] seconds;

    Coordinator(Clock clock, Consumer<String> events, Writer log) {
        this.clock = clock;
        this.events = events;
        this.log = log;
    }

    /** 開始處理指令，直到結束為止。回傳程式的結束代碼。 */
    int run(List<EventLoop> loops, String version) {
        this.loops = loops;
        emit("ready", "version", version, "protocol", Packets.PROTOCOL);
        while (state != State.EXITED) {
            try {
                Runnable next = deadline == Long.MAX_VALUE ? inbox.take()
                    : inbox.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (next == null) {
                    fail("timeout", "等待內部工作逾時：" + state);
                } else {
                    next.run();
                }
            } catch (UncheckedIOException e) {
                fatal("io_error", "無法寫入 loadgen.ndjson：" + e.getCause().getMessage());
            } catch (RuntimeException e) {
                fatal("internal", e.toString());
            } catch (InterruptedException _) {
                fatal("internal", "主執行緒被中斷");
            }
        }
        return fatal ? EXIT_FATAL : EXIT_OK;
    }

    // ---------------------------------------------------------------- 指令

    void line(String line) {
        inbox.add(() -> {
            if (!line.isBlank()) {
                receive(line);
            }
        });
    }

    /** stdin 關閉等於收到 quit。沒有編號可用，所以接著上一個指令編號。 */
    void inputClosed() {
        inbox.add(() -> {
            if (state != State.QUITTING) {
                quit(new Command.Quit(Math.min(lastSeq, Integer.MAX_VALUE - 1) + 1));
            }
        });
    }

    private void receive(String line) {
        Command command;
        try {
            command = Command.parse(line);
        } catch (Command.BadRequest e) {
            if (e.seq == 0) {
                fatal("bad_request", "無法辨識指令編號：" + e.getMessage());
            } else {
                lastSeq = Math.max(lastSeq, e.seq);
                error(e.seq, "bad_request", e.getMessage(), true);
            }
            return;
        }
        int seq = command.seq();
        int expected = lastSeq + 1;
        lastSeq = Math.max(lastSeq, seq);
        if (seq != expected) {
            error(seq, "bad_request", "seq 應為 " + expected, true);
        } else if (command instanceof Command.Quit quit && state != State.QUITTING) {
            quit(quit);
        } else if (pending != null) {
            error(seq, "busy", "指令 " + pending.seq() + " 還沒結束", true);
        } else {
            switch (command) {
                case Command.Join join when state == State.READY -> join(join);
                case Command.Path path when state == State.JOINED -> {
                    begin(path, State.PATH_PENDING, 10_000 - REPLY_MARGIN_MS);
                    acknowledged = 0;
                    loops.forEach(loop -> loop.path(seq, path.movement()));
                }
                case Command.Measure measure when state == State.JOINED -> measure(measure);
                case Command.Leave leave when state == State.JOINED -> {
                    begin(leave, State.LEAVING, 30_000 - REPLY_MARGIN_MS);
                    closeAll(seq);
                }
                default -> error(seq, "bad_state", state + " 不接受這個指令", true);
            }
        }
    }

    private void join(Command.Join join) {
        begin(join, State.JOINING, (join.count() - 1L) * join.intervalMs() + 60_000 - REPLY_MARGIN_MS);
        botCount = join.count();
        long start = System.nanoTime();
        for (int i = 0; i < loops.size(); i++) {
            loops.get(i).join(i, loops.size(), botCount, start, join.intervalMs(), join.viewDistance());
        }
    }

    @SuppressWarnings("unchecked")
    private void measure(Command.Measure measure) {
        if (measure.measureStartT() - clock.t() < MIN_LEAD_MS) {
            error(measure.seq(), "start_in_past", "距離量測開始不到 " + MIN_LEAD_MS + " 毫秒", true);
            return;
        }
        long windowMs = measure.buckets() * (long) Command.BUCKET_MS;
        begin(measure, State.MEASURING, measure.measureStartT() - clock.t() + windowMs + 30_000 - REPLY_MARGIN_MS);
        samples = new List[measure.buckets()];
        reports = new int[measure.buckets()];
        nextBucket = 0;
        lines = 0;
        moves = new long[botCount];
        seconds = new double[botCount];
        long startNanos = clock.nanosAt(measure.measureStartT());
        loops.forEach(loop -> loop.measure(measure.seq(), startNanos, measure.buckets()));
        emit("measuring", "seq", measure.seq(), "step", measure.step());
    }

    private void quit(Command.Quit quit) {
        if (pending != null) {
            error(pending.seq(), "aborted", "被 quit 中斷", true);
        }
        begin(quit, State.QUITTING, 30_000 - REPLY_MARGIN_MS);
        closeAll(quit.seq());
    }

    private void closeAll(int seq) {
        acknowledged = 0;
        closedCount = 0;
        loops.forEach(loop -> loop.closeAll(seq));
        if (loops.isEmpty()) {
            allClosed(seq, 0);
        }
    }

    private void begin(Command command, State during, long timeoutMs) {
        pending = command;
        state = during;
        deadline = System.nanoTime() + timeoutMs * 1_000_000;
    }

    private void complete(State next) {
        pending = null;
        state = next;
        deadline = Long.MAX_VALUE;
    }

    // ---------------------------------------------------------------- 事件迴圈的回報

    @Override
    public void joined(int bot, long t, double joinMs) {
        inbox.add(() -> {
            write(Json.object("t", t, "type", "join", "player", Bot.name(bot), "joinMs", round(joinMs)));
            if (state != State.JOINING) {
                return;
            }
            emit("joined", "player", Bot.name(bot));
            if (++joinedCount == botCount) {
                flushLog();
                int seq = pending.seq();
                complete(State.JOINED);
                emit("bots_ready", "seq", seq, "count", botCount);
            }
        });
    }

    @Override
    public void joinFailed(int bot, String reason) {
        inbox.add(() -> {
            if (state == State.JOINING) {
                fail("join_failed", Bot.name(bot) + " " + reason);
            }
        });
    }

    @Override
    public void left(int bot, long t, LeaveCause cause, String detail) {
        inbox.add(() -> {
            String shown = detail == null ? null : limit(detail, DETAIL_LIMIT);
            write(Json.object("t", t, "type", "leave", "player", Bot.name(bot), "cause", cause.id, "detail", shown));
            if (cause == LeaveCause.COMMAND) {
                return;
            }
            flushLog();
            emit("player_left", "player", Bot.name(bot), "cause", cause.id, "detail", shown);
            if (state == State.JOINING) {
                fail("join_failed", Bot.name(bot) + " 在其他 bot 連線完成前離線");
            }
        });
    }

    @Override
    public void pathApplied(int seq) {
        inbox.add(() -> {
            if (waitingFor(seq) && ++acknowledged == loops.size()) {
                complete(State.JOINED);
                emit("path_set", "seq", seq);
            }
        });
    }

    @Override
    public void bucket(int seq, int bucket, long t, List<EventLoop.Sample> part) {
        inbox.add(() -> {
            if (!waitingFor(seq) || !(pending instanceof Command.Measure measure)) {
                return;
            }
            if (samples[bucket] == null) {
                samples[bucket] = new ArrayList<>(botCount);
            }
            samples[bucket].addAll(part);
            reports[bucket]++;
            while (nextBucket < reports.length && reports[nextBucket] == loops.size()) {
                writeBucket(measure.step(), nextBucket, t);
                samples[nextBucket++] = null;
            }
            if (nextBucket == reports.length) {
                complete(State.JOINED);
                emit("measured", "seq", seq, "step", measure.step(),
                    "lines", new Json.Raw(Json.object("rate", lines)), "minMovesPerSec", minMovesPerSecond());
            }
        });
    }

    private void writeBucket(int step, int bucket, long t) {
        samples[bucket].sort(Comparator.comparingInt(EventLoop.Sample::bot));
        for (EventLoop.Sample s : samples[bucket]) {
            double connected = round(s.nanos() / 1e9);
            moves[s.bot()] += s.moves();
            seconds[s.bot()] += connected;
            write(Json.object("t", t, "type", "rate", "step", step, "bucket", bucket, "player", Bot.name(s.bot()),
                "moves", s.moves(), "seconds", connected, "packetsIn", s.packetsIn(), "bytesIn", s.bytesIn(),
                "bytesOut", s.bytesOut()));
            lines++;
        }
        flushLog();
    }

    /** 整個量測時段都不在線上的 bot 沒有送出頻率可言，不列入。全部都不在線上時是 0。 */
    private double minMovesPerSecond() {
        double min = Double.MAX_VALUE;
        for (int i = 0; i < botCount; i++) {
            if (seconds[i] > 0) {
                min = Math.min(min, moves[i] / seconds[i]);
            }
        }
        return min == Double.MAX_VALUE ? 0 : round(min);
    }

    @Override
    public void allClosed(int seq, int count) {
        inbox.add(() -> {
            if (!waitingFor(seq)) {
                return;
            }
            closedCount += count;
            if (++acknowledged < loops.size()) {
                return;
            }
            flushLog();
            if (state == State.LEAVING) {
                complete(State.LEFT);
                emit("left", "seq", seq, "count", closedCount);
            } else {
                complete(State.EXITED);
                emit("bye", "seq", seq);
            }
        });
    }

    @Override
    public void crashed(EventLoop loop, Throwable cause) {
        cause.printStackTrace();
        inbox.add(() -> {
            loops = loops.stream().filter(other -> other != loop).toList();
            fatal("internal", "事件迴圈異常結束：" + cause);
        });
    }

    private boolean waitingFor(int seq) {
        return pending != null && pending.seq() == seq;
    }

    // ---------------------------------------------------------------- 輸出

    /** 目前的指令失敗，之後只接受 quit。 */
    private void fail(String code, String message) {
        int seq = pending.seq();
        boolean quitting = state == State.QUITTING;
        complete(State.FAILED);
        error(seq, code, message, false);
        if (quitting) {
            state = State.EXITED;
            fatal = true;
        }
    }

    private void fatal(String code, String message) {
        if (pending != null) {
            fail(code, message);
        }
        fatal = true;
        if (state != State.EXITED) {
            state = State.FAILED;
        }
        emit("fatal", "code", code, "message", limit(message, MESSAGE_LIMIT));
    }

    private void error(int seq, String code, String message, boolean recoverable) {
        emit("error", "seq", seq, "code", code, "message", limit(message, MESSAGE_LIMIT), "recoverable", recoverable);
    }

    private void emit(String event, Object... fields) {
        events.accept(event(clock.t(), event, fields));
    }

    static String event(long t, String event, Object... fields) {
        Object[] all = new Object[fields.length + 6];
        Arrays.setAll(all, i -> i < 6 ? null : fields[i - 6]);
        all[0] = "src";
        all[1] = "loadgen";
        all[2] = "event";
        all[3] = event;
        all[4] = "t";
        all[5] = t;
        return Json.object(all);
    }

    private void write(String line) {
        try {
            log.write(line);
            log.write('\n');
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void flushLog() {
        try {
            log.flush();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static double round(double value) {
        return Math.round(value * 1000) / 1000.0;
    }

    /** schema 的長度以 Unicode 字元計算。 */
    static String limit(String text, int max) {
        return text.codePointCount(0, text.length()) <= max ? text : text.substring(0, text.offsetByCodePoints(0, max));
    }
}
