package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CommandRunTest {

    private static final CommandSyntaxException ERROR = new SimpleCommandExceptionType(() -> "沒有方塊被改變").create();

    @Test
    void 立刻執行的結果回到指令() {
        final CommandRun run = new CommandRun(true);
        assertTrue(run.result(7));
        assertEquals(7, run.finish(0));
    }

    @Test
    void 立刻執行的錯誤由指令丟出() {
        final CommandRun run = new CommandRun(true);
        assertTrue(run.fail(ERROR));
        assertSame(ERROR, assertThrows(CommandSyntaxException.class, () -> throwing(run)));
    }

    private static void throwing(final CommandRun run) throws CommandSyntaxException {
        run.finish(0);
    }

    @Test
    void 指令結束後才執行的工作自己傳送訊息() {
        final CommandRun run = new CommandRun(true);
        assertEquals(1, run.finish(1));
        assertFalse(run.fail(ERROR));
        assertFalse(run.result(5));
    }

    /** 等待區塊時順便執行到別的指令的回呼，不可以改到目前指令的結果。 */
    @Test
    void 別的指令的回呼不影響目前的指令() {
        final CommandRun earlier = new CommandRun(true);
        earlier.finish(0);
        final CommandRun current = new CommandRun(true);
        assertFalse(earlier.fail(ERROR));
        current.result(3);
        assertEquals(3, current.finish(0));
    }

    @Test
    void 不接受別的執行緒的結果() throws InterruptedException {
        final CommandRun run = new CommandRun(true);
        final AtomicBoolean accepted = new AtomicBoolean(true);
        final Thread other = new Thread(() -> accepted.set(run.result(9)));
        other.start();
        other.join();
        assertFalse(accepted.get());
        assertEquals(1, run.finish(1));
    }

    @Test
    void 沒有啟用時和延後執行相同() {
        final CommandRun run = new CommandRun(false);
        assertFalse(run.result(9));
        assertFalse(run.fail(ERROR));
        assertEquals(1, run.finish(1));
    }
}
