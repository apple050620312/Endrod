package lightcone.region;

import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import lightcone.plugin.ActionHold;
import lightcone.world.WorldUnloadedException;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * 其他區域要交給玩家的結果，由玩家自己的 tick 依序處理。
 *
 * <p>跟著玩家物件走，所以換區域、換世界或等待重生時不會遺失。登出時先處理完再存檔，之後放進來的會被拒絕，和玩家已經離線相同。
 */
public final class PlayerInbox {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 登出時最多處理幾輪。處理的過程可能又放入新的，不可以因此沒完沒了，擋住登出與關閉伺服器。 */
    private static final int MAX_ROUNDS = 64;

    private ArrayDeque<Consumer<ServerPlayer>> queue = new ArrayDeque<>();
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

    /**
     * 由擁有玩家的執行緒呼叫。
     *
     * @throws WorldUnloadedException 等待外掛時玩家被移走，原本的世界也卸載了。還沒做完的留給玩家之後的 tick
     */
    public void drain(final ServerPlayer player) {
        if (!this.waiting) {
            return;
        }
        final ArrayDeque<Consumer<ServerPlayer>> actions;
        synchronized (this) {
            actions = this.queue;
            this.queue = new ArrayDeque<>();
            this.waiting = false;
        }
        for (Consumer<ServerPlayer> action; (action = actions.peek()) != null; actions.remove()) {
            try {
                ActionHold.beforeAction(ActionHold.ANY); // 做到一半才等的話，重做時先前加過的分數會多算一次
                action.accept(player);
            } catch (final WorldUnloadedException ex) {
                this.putBack(actions); // 動作開始之前的等待丟出的，這一個還沒有開始做
                throw ex;
            } catch (final Exception ex) {
                LOGGER.error("處理其他區域交給玩家的結果時發生錯誤", ex);
            }
        }
    }

    private synchronized void putBack(final ArrayDeque<Consumer<ServerPlayer>> actions) {
        actions.addAll(this.queue);
        this.queue = actions;
        this.waiting = true;
    }

    /** 登出、存檔之前呼叫。之後沒有機會再做，所以原本的世界卸載了也要做完。 */
    public void close(final ServerPlayer player) {
        for (int round = 1; ; ++round) {
            this.drainForClose(player);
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
        this.drainForClose(player);
    }

    private void drainForClose(final ServerPlayer player) {
        try {
            this.drain(player);
        } catch (final WorldUnloadedException ex) {
            // 等待已經結束，下一輪接著做
        }
    }
}
