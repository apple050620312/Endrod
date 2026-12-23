package lightcone.plugin;

import java.util.concurrent.atomic.LongAdder;

/** 單一外掛的累計統計。 */
public final class GateStats {

    /**
     * 累計值；要取得一段期間的數字，請用兩次快照相減。各欄位分別讀取，彼此可能差一次呼叫。
     *
     * @param calls             呼叫次數，含巢狀
     * @param runNanos          持有權杖執行的時間；巢狀呼叫算在內層外掛，等待獨占或等別人歸還的時間不計
     * @param blockedNanos      其他執行緒因為它持有或要求權利而等待的時間總和
     * @param borrows           執行到一半才取得獨占的次數
     * @param borrowWaitNanos   上述獨占的等待時間
     * @param reserves          執行前就取得獨占的次數
     * @param reserveWaitNanos  上述獨占的等待時間
     * @param followBorrows     等權杖時區域被別人存取過，醒來接著取得獨占的次數
     * @param stuckFollows      其中有人和鎖互相卡住，仍有區域不能存取的次數
     * @param holds             通知外掛之前就先取得權杖、保留到工作單位結束的次數
     * @param advances          取得獨占後，為了存取卡在鎖上或剛醒來的執行緒的區域，讓別人再往前走的次數
     * @param lockHandoffs      執行時卡在別人的鎖上，權杖先轉給對方的次數
     * @param halfDone          其中對方的區域可能正被它改到一半的次數
     * @param lockPasses        執行時卡在別人的鎖上，對方不需要權利、只是先往下走的次數
     * @param conflicts         無法存取其他區域而丟出例外的次數
     */
    public record Snapshot(long calls, long runNanos, long blockedNanos, long borrows, long borrowWaitNanos,
                           long reserves, long reserveWaitNanos, long followBorrows, long stuckFollows, long holds,
                           long advances, long lockHandoffs, long halfDone, long lockPasses, long conflicts) {
    }

    final String plugin;
    final LongAdder calls = new LongAdder();
    final LongAdder runNanos = new LongAdder();
    final LongAdder blockedNanos = new LongAdder();
    final LongAdder borrows = new LongAdder();
    final LongAdder borrowWaitNanos = new LongAdder();
    final LongAdder reserves = new LongAdder();
    final LongAdder reserveWaitNanos = new LongAdder();
    final LongAdder followBorrows = new LongAdder();
    final LongAdder stuckFollows = new LongAdder();
    final LongAdder holds = new LongAdder();
    final LongAdder advances = new LongAdder();
    final LongAdder lockHandoffs = new LongAdder();
    final LongAdder lockPasses = new LongAdder();
    final LongAdder halfDone = new LongAdder();
    final LongAdder conflicts = new LongAdder();

    GateStats(String plugin) {
        this.plugin = plugin;
    }

    Snapshot snapshot() {
        return new Snapshot(calls.sum(), runNanos.sum(), blockedNanos.sum(), borrows.sum(), borrowWaitNanos.sum(),
            reserves.sum(), reserveWaitNanos.sum(), followBorrows.sum(), stuckFollows.sum(), holds.sum(),
            advances.sum(), lockHandoffs.sum(), halfDone.sum(), lockPasses.sum(), conflicts.sum());
    }
}
