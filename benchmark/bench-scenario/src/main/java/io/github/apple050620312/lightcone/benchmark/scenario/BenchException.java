package io.github.apple050620312.lightcone.benchmark.scenario;

/** 會變成 {@code error} 或 {@code fatal} 事件的失敗。 */
public final class BenchException extends RuntimeException {

    private final ErrorCode code;
    private final boolean recoverable;

    public BenchException(final ErrorCode code, final String message, final boolean recoverable, final Throwable cause) {
        super(message, cause);
        this.code = code;
        this.recoverable = recoverable;
    }

    /** 無法繼續的失敗。 */
    public BenchException(final ErrorCode code, final String message) {
        this(code, message, false, null);
    }

    /** 拒絕指令，沒有留下副作用。 */
    public static BenchException rejected(final ErrorCode code, final String message) {
        return new BenchException(code, message, true, null);
    }

    public ErrorCode code() {
        return this.code;
    }

    public boolean recoverable() {
        return this.recoverable;
    }
}
