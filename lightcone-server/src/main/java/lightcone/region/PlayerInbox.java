package lightcone.region;

import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * 其他區域要交給玩家的結果，由玩家自己的 tick 依序處理。
 *
 * <p>跟著玩家物件走，所以換區域、換世界或等待重生時不會遺失。登出時先處理完再存檔，之後放進來的會被拒絕，和玩家已經離線相同。
 */
public final class PlayerInbox {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 登出時最多處理幾輪。處理的過程可能又放入新的，不可以因此沒完沒了，擋住登出與停服。 */
    private static final int MAX_ROUNDS = 64;

    private Queue<Consumer<ServerPlayer>> queue = new ArrayDeque<>();
    private volatile boolean waiting;
    private boolean closed;

    /** @return 玩家已經登出時回傳 false */
    public synchronized boolean offer(final Consumer<ServerPlayer> action) {
        if (this.closed) {
            return false;
        }
        this.queue.add(action);
        this.waiting = true;
        return true;
    }

    /** 由擁有玩家的執行緒呼叫。 */
    public void drain(final ServerPlayer player) {
        if (!this.waiting) {
            return;
        }
        final Queue<Consumer<ServerPlayer>> actions;
        synchronized (this) {
            actions = this.queue;
            this.queue = new ArrayDeque<>();
            this.waiting = false;
        }
        for (final Consumer<ServerPlayer> action : actions) {
            try {
                action.accept(player);
            } catch (final Exception ex) {
                LOGGER.error("處理其他區域交給玩家的結果時發生錯誤", ex);
            }
        }
    }

    /** 登出、存檔之前呼叫。 */
    public void close(final ServerPlayer player) {
        for (int round = 1; ; ++round) {
            this.drain(player);
            synchronized (this) {
                if (this.queue.isEmpty()) {
                    this.closed = true;
                    return;
                }
                if (round == MAX_ROUNDS) {
                    this.closed = true;
                    break;
                }
            }
        }
        this.drain(player);
    }
}
