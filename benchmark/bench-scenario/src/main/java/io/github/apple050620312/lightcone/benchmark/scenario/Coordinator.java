package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonObject;
import io.github.apple050620312.lightcone.benchmark.scenario.Command.State;
import io.github.apple050620312.lightcone.benchmark.scenario.Command.Type;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 控制協定的狀態機。
 *
 * <p>指令從 console 執行緒進來後立刻回到呼叫端；每個指令的流程在自己的執行緒上進行，
 * 伺服器卡住時仍然能回報逾時。所有狀態變更與事件輸出都在同一把鎖內，順序就是 runner 看到的順序。
 */
public final class Coordinator {

    private static final int MAX_MESSAGE = 500;
    private static final int MIN_LEAD_MS = 500;

    /** 進行中的指令。 */
    static final class Operation {
        final Command command;
        final State before;
        volatile boolean cancelled;
        private Thread thread;

        Operation(final Command command, final State before) {
            this.command = command;
            this.before = before;
        }
    }

    private final RunClock clock;
    private final Consumer<String> output;
    private final BiConsumer<String, Throwable> log;

    private State state = State.BOOT;
    private int lastSeq;
    private int currentStep = -1;
    private Operation current;
    private Flows flows;
    private boolean closed;

    /** @param output 收到單行 JSON，負責寫進 log */
    public Coordinator(final RunClock clock, final Consumer<String> output, final BiConsumer<String, Throwable> log) {
        this.clock = clock;
        this.output = output;
        this.log = log;
    }

    public synchronized void ready(final Flows flows, final String pluginVersion) {
        this.flows = flows;
        this.state = State.READY;
        final JsonObject event = this.event("ready");
        event.addProperty("pluginVersion", pluginVersion);
        event.addProperty("scenarioId", flows.scenario().id());
        event.addProperty("scenarioVersion", flows.scenario().version());
        event.addProperty("serverKind", flows.serverKind());
        this.emit(event);
    }

    public synchronized void fatal(final ErrorCode code, final String message, final Throwable cause) {
        this.log.accept(message, cause);
        if (this.closed || this.state == State.FAILED || this.state == State.FINISHED || this.state == State.ABORTED || this.state == State.BUILT) {
            return;
        }
        final Operation op = this.current;
        if (op != null) {
            // 進行中的指令仍要有剛好一個結束回覆
            this.stop(op);
            this.error(op.command.seq(), code, message, false);
        }
        this.state = State.FAILED;
        if (this.flows != null) {
            this.flows.cancelAll();
        }
        final JsonObject event = this.event("fatal");
        event.addProperty("code", code.id());
        event.addProperty("message", trim(message));
        this.emit(event);
    }

    /** 伺服器停止時呼叫，之後不再輸出任何事件。 */
    public synchronized void close() {
        this.closed = true;
        if (this.current != null) {
            this.stop(this.current);
        }
        if (this.flows != null) {
            this.flows.cancelAll();
        }
    }

    public synchronized void submit(final String[] args) {
        final Command command;
        try {
            if (args.length != 1) {
                throw new IllegalArgumentException("必須剛好一個參數，JSON 裡不可以有空白");
            }
            command = Command.parse(Json.parseObject(args[0]));
            if (command.seq() <= this.lastSeq) {
                throw new IllegalArgumentException("seq 必須大於 " + this.lastSeq);
            }
        } catch (final IllegalArgumentException e) {
            // 讀不出 seq 時，用下一個應有的編號回覆
            final int found = Command.seqOf(String.join(" ", args));
            final int seq = found == 0 ? this.lastSeq + 1 : found;
            this.lastSeq = Math.max(this.lastSeq, seq);
            this.error(seq, ErrorCode.BAD_REQUEST, e.getMessage(), true);
            return;
        }
        this.lastSeq = command.seq();
        try {
            this.accept(command);
        } catch (final BenchException e) {
            this.error(command.seq(), e.code(), e.getMessage(), e.recoverable());
        }
    }

    private void accept(final Command command) {
        final Type type = command.type();
        if (this.current != null && (type != Type.ABORT || this.current.command.type() == Type.ABORT)) {
            throw BenchException.rejected(ErrorCode.BUSY, "前一個指令還沒結束");
        }
        if (!type.from.contains(this.state)) {
            throw BenchException.rejected(ErrorCode.BAD_STATE, this.state + " 不接受 " + type);
        }
        switch (type) {
            case STEP -> {
                if (command.scenarioStep() >= this.flows.scenario().steps().size()) {
                    throw BenchException.rejected(ErrorCode.SCENARIO_MISMATCH, "scenarioStep " + command.scenarioStep() + " 不存在");
                }
            }
            case CHECK, MEASURE -> {
                if (command.step() != this.currentStep) {
                    throw BenchException.rejected(ErrorCode.SCENARIO_MISMATCH, "目前是 step " + this.currentStep + "，不是 " + command.step());
                }
                if (type == Type.MEASURE && command.measureStartT() - this.clock.now() < MIN_LEAD_MS) {
                    throw BenchException.rejected(ErrorCode.START_IN_PAST, "量測開始時間太近或已過");
                }
            }
            case ABORT -> {
                final Operation interrupted = this.current;
                if (interrupted != null) {
                    this.stop(interrupted);
                    this.error(interrupted.command.seq(), ErrorCode.ABORTED, interrupted.command.type() + " 被 abort 中斷", true);
                }
            }
            default -> { }
        }

        final Operation op = new Operation(command, this.state);
        this.current = op;
        this.state = type.during;
        if (type == Type.STEP) {
            this.currentStep = command.step();
        } else if (type == Type.MEASURE) {
            this.flows.arm(command);
            this.state = State.MEASURING;
            final JsonObject event = this.reply("measuring", command);
            event.addProperty("step", command.step());
            this.emit(event);
        }
        op.thread = Thread.ofPlatform().daemon().name("bench-scenario-" + type).start(() -> this.run(op));
    }

    private void run(final Operation op) {
        try {
            final JsonObject event = this.reply(op.command.type().success, op.command);
            this.flows.run(op, event, (done, total) -> this.progress(op, done, total));
            this.succeed(op, event);
        } catch (final InterruptedException e) {
            this.fail(op, new BenchException(ErrorCode.INTERNAL, "流程被中斷", false, e));
        } catch (final BenchException e) {
            this.fail(op, e);
        } catch (final Throwable e) {
            this.fail(op, new BenchException(ErrorCode.INTERNAL, "未預期的錯誤：" + e, false, e));
        }
    }

    private synchronized void succeed(final Operation op, final JsonObject event) {
        if (this.current != op || this.closed) {
            return;
        }
        this.current = null;
        this.state = op.command.type().to;
        event.addProperty("t", this.clock.now());
        this.emit(event);
    }

    private synchronized void fail(final Operation op, final BenchException e) {
        if (this.current != op || this.closed) {
            return;
        }
        this.current = null;
        this.state = e.recoverable() ? op.before : State.FAILED;
        this.log.accept(op.command.type() + " 失敗：" + e.getMessage(), e.getCause());
        if (!e.recoverable()) {
            this.flows.cancelAll();
        }
        this.error(op.command.seq(), e.code(), e.getMessage(), e.recoverable());
    }

    private synchronized void progress(final Operation op, final int done, final int total) {
        if (this.current != op || this.closed) {
            return;
        }
        final JsonObject event = this.reply("progress", op.command);
        event.addProperty("done", done);
        event.addProperty("total", total);
        this.emit(event);
    }

    private void stop(final Operation op) {
        op.cancelled = true;
        this.current = null;
        if (op.thread != null) {
            op.thread.interrupt();
        }
    }

    private void error(final int seq, final ErrorCode code, final String message, final boolean recoverable) {
        final JsonObject event = this.event("error");
        event.addProperty("seq", seq);
        event.addProperty("code", code.id());
        event.addProperty("message", trim(message));
        event.addProperty("recoverable", recoverable);
        this.emit(event);
    }

    private JsonObject reply(final String name, final Command command) {
        final JsonObject event = this.event(name);
        event.addProperty("seq", command.seq());
        return event;
    }

    private JsonObject event(final String name) {
        final JsonObject event = new JsonObject();
        event.addProperty("src", "scenario");
        event.addProperty("event", name);
        event.addProperty("t", this.clock.now());
        return event;
    }

    private void emit(final JsonObject event) {
        if (!this.closed) {
            this.output.accept(Json.ascii(event));
        }
    }

    private static String trim(final String message) {
        final String text = message == null ? "" : message;
        return text.length() <= MAX_MESSAGE ? text : text.substring(0, MAX_MESSAGE);
    }
}
