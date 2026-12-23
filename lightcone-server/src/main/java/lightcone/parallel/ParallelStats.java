package lightcone.parallel;

import java.util.concurrent.atomic.LongAdder;

/** 累計統計。每次呼叫結束時才寫入，巢狀呼叫的時間算在外層。 */
public final class ParallelStats {

    /**
     * 累計值；要取得一段期間的數字，請用兩次快照相減。各欄位分別讀取，彼此可能差一次呼叫。
     *
     * @param sequentialCalls 依序執行的次數
     * @param sequentialNanos 依序執行的時間
     * @param parallelCalls   平行執行的次數
     * @param dispatchNanos   呼叫者登記工作與喚醒工作者的時間
     * @param computeNanos    平行執行時，呼叫者自己計算的時間
     * @param waitNanos       呼叫者等待其他小包結束的時間
     * @param workerNanos     工作者計算的時間；除以經過時間就是平均占用的核心數
     * @param limitedHelps    有小包可領，工作者卻因總數上限而沒有加入或中途退出的次數；近似值
     */
    public record Snapshot(long sequentialCalls, long sequentialNanos, long parallelCalls, long dispatchNanos,
                           long computeNanos, long waitNanos, long workerNanos, long limitedHelps) {
    }

    private final LongAdder sequentialCalls = new LongAdder();
    private final LongAdder sequentialNanos = new LongAdder();
    private final LongAdder parallelCalls = new LongAdder();
    private final LongAdder dispatchNanos = new LongAdder();
    private final LongAdder computeNanos = new LongAdder();
    private final LongAdder waitNanos = new LongAdder();
    private final LongAdder workerNanos = new LongAdder();
    private final LongAdder limitedHelps = new LongAdder();

    void addSequential(long nanos) {
        sequentialCalls.increment();
        sequentialNanos.add(nanos);
    }

    void addParallel(long dispatch, long compute, long waiting, long worker, long limited) {
        parallelCalls.increment();
        dispatchNanos.add(dispatch);
        computeNanos.add(compute);
        waitNanos.add(waiting);
        workerNanos.add(worker);
        limitedHelps.add(limited);
    }

    Snapshot snapshot() {
        return new Snapshot(sequentialCalls.sum(), sequentialNanos.sum(), parallelCalls.sum(), dispatchNanos.sum(),
            computeNanos.sum(), waitNanos.sum(), workerNanos.sum(), limitedHelps.sum());
    }
}
