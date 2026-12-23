package lightcone.command;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/** 暫時不能停住其他區域而延後的指令。同一個來源之後的指令也要排在後面，才會依輸入順序生效。 */
public final class PendingCommands {

    private static final class Entry {

        private final Runnable command;
        /** 已經開始執行；做完才會從佇列移除。 */
        private boolean started;

        private Entry(final Runnable command) {
            this.command = command;
        }
    }

    /** 每個來源還沒做完的指令，依輸入順序。佇列只在這個 map 的 compute 裡存取。 */
    private final ConcurrentHashMap<Object, Queue<Entry>> waiting = new ConcurrentHashMap<>();
    /** 這條執行緒正在補做的指令的來源。 */
    private final ThreadLocal<Object> running = new ThreadLocal<>();

    /** @return 前面還有這個來源的指令沒有做完，新的指令也要延後 */
    public boolean mustWait(final Object source) {
        return !this.waiting.isEmpty() && this.waiting.containsKey(source) && !this.isRunning();
    }

    public boolean isRunning() {
        return this.running.get() != null;
    }

    /**
     * 每個指令可以排進不同的地方，先輸入的不一定先輪到。輪到時把這個來源更早輸入的一起做完，之後輪到它們時就不再執行。
     *
     * @param executor 在獨占下執行
     */
    public void add(final Object source, final Executor executor, final Runnable command) {
        final Entry entry = new Entry(command);
        this.waiting.compute(source, (key, queue) -> {
            final Queue<Entry> entries = queue == null ? new ArrayDeque<>() : queue;
            entries.add(entry);
            return entries;
        });
        executor.execute(() -> this.runThrough(source, entry));
    }

    private void runThrough(final Object source, final Entry last) {
        for (Entry next; (next = this.next(source, last)) != null; ) {
            boolean failed = true;
            try {
                this.running.set(source);
                next.command.run();
                failed = false;
            } finally {
                this.running.remove();
                this.remove(source, next);
                if (failed) {
                    this.runThrough(source, last); // 前面的出錯時，後面的仍要執行
                }
            }
        }
    }

    /** @return 最早輸入、還沒開始的指令；{@code last} 已經開始時是 null */
    private Entry next(final Object source, final Entry last) {
        final Entry[] found = new Entry[1];
        this.waiting.computeIfPresent(source, (key, queue) -> {
            if (!last.started) {
                for (final Entry entry : queue) {
                    if (!entry.started) {
                        entry.started = true;
                        found[0] = entry;
                        break;
                    }
                }
            }
            return queue;
        });
        return found[0];
    }

    private void remove(final Object source, final Entry entry) {
        this.waiting.computeIfPresent(source, (key, queue) -> {
            queue.remove(entry);
            return queue.isEmpty() ? null : queue;
        });
    }
}
