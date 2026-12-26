package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class PendingCommandsTest {

    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final PendingCommands pending = new PendingCommands();
    private final List<String> done = new ArrayList<>();

    /** 和核心相同的規則：前面還有延後的指令，或現在取不到獨占時延後。 */
    private void input(final String source, final String command, final boolean ready) {
        if (!this.pending.mustWait(source) && (ready || this.pending.isRunning())) {
            this.done.add(command);
        } else {
            this.pending.add(source, this.queue::add, () -> this.input(source, command, true));
        }
    }

    @Test
    void 延後的指令之後輸入的也依序執行() {
        this.input("主控台", "give", false);
        this.input("主控台", "clear", true);
        assertEquals(List.of(), this.done);
        this.queue.poll().run();
        this.input("主控台", "summon", true);
        while (!this.queue.isEmpty()) {
            this.queue.poll().run();
        }
        this.input("主控台", "tag", true);
        assertEquals(List.of("give", "clear", "summon", "tag"), this.done);
    }

    /** 安全點停不住其他區域時，工作會轉給全域區域；轉走之後輸入的指令不可以先做。 */
    @Test
    void 轉給全域區域之後輸入的指令也依序執行() {
        final DeferredRuns deferred = new DeferredRuns();
        final AtomicBoolean conflict = new AtomicBoolean(true);
        final LaterRuns later = new LaterRuns(this.queue::add, this.queue::add, run -> {
            if (!conflict.get()) {
                run.run();
            }
            return !conflict.get();
        }, () -> false);
        final Runnable safepoint = () -> {
            for (Runnable run; (run = deferred.poll()) != null; ) {
                if (conflict.get()) {
                    later.add(run);
                } else {
                    run.run();
                }
            }
        };
        this.pending.add("玩家", deferred::add, () -> this.done.add("give"));
        safepoint.run();
        conflict.set(false);
        assertTrue(this.pending.mustWait("玩家"));
        this.pending.add("玩家", deferred::add, () -> this.done.add("clear"));
        this.pending.add("別人", deferred::add, () -> this.done.add("別人的指令"));
        safepoint.run();
        assertEquals(List.of("give", "clear", "別人的指令"), this.done);
        assertFalse(this.pending.mustWait("玩家"));
        while (!this.queue.isEmpty()) {
            this.queue.poll().run();
        }
        assertEquals(List.of("give", "clear", "別人的指令"), this.done);
    }

    @Test
    void 前面的指令出錯時仍然執行自己的() {
        final ArrayDeque<Runnable> own = new ArrayDeque<>();
        this.pending.add("甲", this.queue::add, () -> {
            throw new IllegalStateException();
        });
        this.pending.add("甲", own::add, () -> this.done.add("clear"));
        assertThrows(IllegalStateException.class, () -> own.poll().run());
        assertEquals(List.of("clear"), this.done);
        assertFalse(this.pending.mustWait("甲"));
        this.queue.poll().run();
        assertFalse(this.pending.isRunning());
    }

    @Test
    void 不影響別的來源() {
        this.input("甲", "give", false);
        this.input("乙", "clear", true);
        assertEquals(List.of("clear"), this.done);
    }

    @Test
    void 指令出錯時後面的不會卡住() {
        this.pending.add("甲", this.queue::add, () -> {
            throw new IllegalStateException();
        });
        assertTrue(this.pending.mustWait("甲"));
        assertThrows(IllegalStateException.class, () -> this.queue.poll().run());
        assertFalse(this.pending.mustWait("甲"));
        assertFalse(this.pending.isRunning());
    }
}
