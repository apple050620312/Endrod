package lightcone.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import lightcone.plugin.ExclusiveCommands;

/**
 * 一次指令的回傳值與錯誤。工作立刻執行時，結果透過這個物件回到指令；延後執行的工作在指令結束之後，或在別的
 * 執行緒上才回報，這時不接受，由工作自己傳送訊息。每次執行各有一個物件，不會收到別的指令的結果。
 */
public final class CommandRun {

    private final Thread thread = Thread.currentThread();
    /** 只由建立它的執行緒讀寫。 */
    private boolean finished;
    private Object result;
    private CommandSyntaxException failure;

    CommandRun(final boolean immediate) {
        this.finished = !immediate;
    }

    /** 沒有啟用獨占的指令時，結果一律和 Folia 相同。 */
    public static CommandRun begin() {
        return new CommandRun(ExclusiveCommands.isEnabled());
    }

    private boolean accepts() {
        return Thread.currentThread() == this.thread && !this.finished;
    }

    /** @return false 表示指令已經結束，沒有人會收到 */
    public boolean result(final Object value) {
        if (!this.accepts()) {
            return false;
        }
        this.result = value;
        return true;
    }

    /** @return true 表示錯誤會由 {@link #finish} 丟出，不需要另外傳送訊息 */
    public boolean fail(final CommandSyntaxException ex) {
        if (!this.accepts()) {
            return false;
        }
        this.failure = ex;
        return true;
    }

    /** @param otherwise 工作還沒執行時的回傳值 */
    @SuppressWarnings("unchecked")
    public <T> T finish(final T otherwise) {
        this.finished = true;
        if (this.failure != null) {
            sneakyThrow(this.failure);
        }
        return this.result == null ? otherwise : (T)this.result;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(final Throwable ex) throws E {
        throw (E)ex;
    }
}
