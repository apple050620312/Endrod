package lightcone.event;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 玩家的一次重生，從要求重生到真的重生為止。
 *
 * <p>事件觸發之後一定要重生完：處理函式可以補血，也可以把玩家傳走，所以血量與傳送都不能代表已經重生。
 */
public final class RespawnTurn {

    /** 每次相隔一個 tick，而且玩家抵達之後才算。 */
    private static final int MAX_RETRIES = 100;

    private final Object credits;
    private volatile boolean decided;
    private volatile boolean used;
    private int retries;

    private RespawnTurn(final Object credits) {
        this.credits = credits;
    }

    /**
     * @param credits 正在播放片尾時，代表這次片尾的物件；死亡後重生是 {@code null}
     * @return 已經有同一種重生在進行時是 {@code null}。播放片尾時還留著死亡後的重生，代表那一次不會再繼續，由新的取代
     */
    static RespawnTurn start(final AtomicReference<RespawnTurn> slot, final Object credits) {
        final RespawnTurn turn = new RespawnTurn(credits);
        for (;;) {
            final RespawnTurn now = slot.get();
            if (now != null && (credits == null || now.credits == credits)) {
                return null;
            }
            if (slot.compareAndSet(now, turn)) {
                return turn;
            }
        }
    }

    /** 重生點已經找到，接著觸發事件。從這裡開始不再看血量。 */
    void decide() {
        this.decided = true;
    }

    /** 事件觸發之前被外掛復活就不用重生。 */
    boolean continues(final AtomicReference<RespawnTurn> slot, final boolean alive) {
        return slot.get() == this && (this.decided || !alive);
    }

    /** 已經移出世界並重設狀態，重生點也用掉了。 */
    public static void use(final AtomicReference<RespawnTurn> slot) {
        final RespawnTurn turn = slot.getAndSet(null);
        if (turn != null) {
            turn.used = true;
        }
    }

    /** 玩家的乘客一直屬於別的區域之類的情況不會自己恢復，不可以每個 tick 重試下去。只有玩家所在的區域會呼叫。 */
    boolean retry() {
        return ++this.retries <= MAX_RETRIES;
    }

    boolean used() {
        return this.used;
    }

    /** 沒有重生完就結束。留著的話，玩家再也不能重生。 */
    void end(final AtomicReference<RespawnTurn> slot) {
        slot.compareAndSet(this, null);
    }
}
