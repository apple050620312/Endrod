package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonObject;
import java.util.EnumSet;
import java.util.Set;

/** console 送來的一個指令。沒有用到的欄位為 0 或 {@code null}。 */
record Command(Type type, int seq, int step, int scenarioStep, String structureSha256, long measureStartT, int buckets) {

    static final int BUCKET_MS = 5000;
    private static final int MAX_INT = Integer.MAX_VALUE;

    enum State {
        BOOT, READY, BUILDING, BUILT, PREPARING, PREPARED, STEPPING, STEP_READY, CHECKING, CHECKED,
        ARMING, MEASURING, STEP_DONE, FINISHING, FINISHED, ABORTING, ABORTED, FAILED
    }

    /** 每個指令的狀態轉移。{@code seconds} 比契約的逾時短，才來得及自己回報 {@code timeout}。 */
    enum Type {
        BUILD(EnumSet.of(State.READY), State.BUILDING, "built", State.BUILT, 1185),
        PREPARE(EnumSet.of(State.READY), State.PREPARING, "prepared", State.PREPARED, 285),
        STEP(EnumSet.of(State.PREPARED, State.STEP_READY, State.CHECKED, State.STEP_DONE), State.STEPPING, "step_ready", State.STEP_READY, 285),
        CHECK(EnumSet.of(State.STEP_READY, State.CHECKED), State.CHECKING, "checked", State.CHECKED, 50),
        /** 從量測時段結束起算。 */
        MEASURE(EnumSet.of(State.CHECKED), State.ARMING, "measured", State.STEP_DONE, 50),
        FINISH(EnumSet.of(State.PREPARED, State.STEP_READY, State.CHECKED, State.STEP_DONE), State.FINISHING, "finished", State.FINISHED, 110),
        ABORT(EnumSet.complementOf(EnumSet.of(State.BOOT, State.BUILT, State.FINISHED, State.ABORTED, State.ABORTING)), State.ABORTING, "aborted", State.ABORTED, 50);

        final Set<State> from;
        final State during;
        final String success;
        final State to;
        final int seconds;

        Type(final Set<State> from, final State during, final String success, final State to, final int seconds) {
            this.from = from;
            this.during = during;
            this.success = success;
            this.to = to;
            this.seconds = seconds;
        }
    }

    static Command parse(final JsonObject json) {
        final Json.Fields f = new Json.Fields(json, "");
        final int seq = f.intValue("seq", 1, MAX_INT);
        final Command command = switch (f.string("cmd", "[a-z]+")) {
            case "build" -> simple(Type.BUILD, seq);
            case "prepare" -> new Command(Type.PREPARE, seq, 0, 0, f.string("structureSha256", "[0-9a-f]{64}"), 0L, 0);
            case "step" -> new Command(Type.STEP, seq, f.intValue("step", 0, MAX_INT), f.intValue("scenarioStep", 0, MAX_INT), null, 0L, 0);
            case "check" -> new Command(Type.CHECK, seq, f.intValue("step", 0, MAX_INT), 0, null, 0L, 0);
            case "measure" -> {
                f.integer("bucketMs", BUCKET_MS, BUCKET_MS);
                yield new Command(Type.MEASURE, seq, f.intValue("step", 0, MAX_INT), 0, null,
                    f.integer("measureStartT", 0L, Long.MAX_VALUE / 2L), f.intValue("buckets", 1, 2880));
            }
            case "finish" -> simple(Type.FINISH, seq);
            case "abort" -> simple(Type.ABORT, seq);
            default -> throw new IllegalArgumentException("cmd 不是已定義的指令");
        };
        f.end();
        return command;
    }

    /** 指令本身不合格時，盡量找出 {@code seq} 讓 runner 對得上；找不到時回傳 0。 */
    static int seqOf(final String text) {
        final java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\"seq\"\\s*:\\s*([1-9][0-9]{0,8})(?![0-9.eE])").matcher(text);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    long measureEndT() {
        return this.measureStartT + (long) this.buckets * BUCKET_MS;
    }

    private static Command simple(final Type type, final int seq) {
        return new Command(type, seq, 0, 0, null, 0L, 0);
    }
}
