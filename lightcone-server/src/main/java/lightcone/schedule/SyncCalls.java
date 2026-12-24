package lightcone.schedule;

import com.mojang.logging.LogUtils;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

/**
 * 登入、聊天執行緒等待舊的同步事件。沒有主執行緒，改由全域 tick 或玩家所在的區域觸發。
 *
 * <p>關閉伺服器時一定要放行，否則等待的執行緒會永遠等下去。
 */
public final class SyncCalls {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Queue<Call> GLOBAL = new ConcurrentLinkedQueue<>();
    /** 有執行緒正在等待的工作，關閉伺服器時逐一取消。 */
    private static final Set<Call> CALLS = ConcurrentHashMap.newKeySet();
    private static volatile boolean closed;

    private SyncCalls() {}

    /**
     * 在全域 tick 執行並等待完成，只能從不負責任何區域的執行緒呼叫。
     *
     * @return false 代表正在關閉伺服器或等待被中斷，{@code work} 沒有執行而且之後也不會執行
     */
    public static boolean call(final Runnable work) {
        final Call call = new Call(work);
        CALLS.add(call);
        GLOBAL.add(call);
        return call.await();
    }

    /** 同 {@link #call(Runnable)}，但在玩家所在的區域執行。玩家已經離線時改由全域 tick 執行。 */
    public static boolean call(final ServerPlayer player, final Runnable work) {
        final Call call = new Call(work);
        CALLS.add(call);
        if (!player.getBukkitEntity().taskScheduler.schedule(entity -> call.run(), entity -> GLOBAL.add(call), 1L)) {
            GLOBAL.add(call);
        }
        return call.await();
    }

    /** 依呼叫順序排到玩家所在的區域，不等待。玩家先離線的話就不執行。 */
    public static void post(final ServerPlayer player, final Runnable work) {
        player.getBukkitEntity().taskScheduler.schedule(entity -> run(work), null, 1L);
    }

    /** 全域 tick 每次呼叫一次。執行途中新增的留到下一次。 */
    public static void tick() {
        if (GLOBAL.isEmpty()) {
            return;
        }
        for (int left = GLOBAL.size(); left > 0; --left) {
            final Call call = GLOBAL.poll();
            if (call == null) {
                return;
            }
            call.run();
        }
    }

    /** 關閉伺服器。必須在等待區域執行緒結束之前呼叫；已經開始的工作會做完，還沒開始的取消。 */
    public static void close() {
        closed = true;
        for (final Call call : CALLS) {
            call.cancel();
        }
    }

    /** 關閉伺服器後不會再有區域或全域 tick 執行工作。 */
    public static boolean isClosed() {
        return closed;
    }

    private static void run(final Runnable work) {
        try {
            work.run();
        } catch (final Exception exception) {
            LOGGER.error("執行同步事件時發生錯誤", exception);
        }
    }

    private static final class Call extends AtomicInteger {

        private static final int WAITING = 0;
        private static final int RUNNING = 1;
        private static final int FINISHED = 2;
        private static final int CANCELLED = 3;

        private final Runnable work;
        private final Thread waiter = Thread.currentThread();

        private Call(final Runnable work) {
            this.work = work;
        }

        private void run() {
            if (!this.compareAndSet(WAITING, RUNNING)) {
                return;
            }
            try {
                SyncCalls.run(this.work);
            } finally {
                this.set(FINISHED);
                LockSupport.unpark(this.waiter);
            }
        }

        private void cancel() {
            if (this.compareAndSet(WAITING, CANCELLED)) {
                LockSupport.unpark(this.waiter);
            }
        }

        private boolean await() {
            // 登記之後才檢查，和 close() 的順序相反，兩邊至少有一邊看得到對方
            if (closed) {
                this.cancel();
            }
            boolean interrupted = false;
            while (this.get() < FINISHED) {
                LockSupport.park(this);
                if (Thread.interrupted()) {
                    interrupted = true;
                    this.cancel();
                }
            }
            CALLS.remove(this);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            return this.get() == FINISHED;
        }
    }
}
