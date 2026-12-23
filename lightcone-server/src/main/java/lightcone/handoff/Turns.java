package lightcone.handoff;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 決定目前由誰處理一組交接中的實體，保證同一時間只有一條執行緒。
 *
 * <p>偶數表示在等待，數字就是等待的那一步；奇數表示有執行緒正在處理。取得與判定停滯都只靠這一個數字，
 * 所以沒有「已經取得、但別人還看不出來」的空檔。
 */
final class Turns {

    // 建立的執行緒一開始就在處理
    private final AtomicInteger stage = new AtomicInteger(1);
    private volatile long lastProgress = System.nanoTime();

    /** 處理完畢，回傳下一步的編號。只有正在處理的執行緒可以呼叫，之後不可以再碰那組實體。 */
    int release() {
        this.lastProgress = System.nanoTime();
        return this.stage.incrementAndGet();
    }

    /** 開始處理某一步。過期的步驟，或已經有人在處理時回傳 false。 */
    boolean begin(final int stage) {
        return this.stage.compareAndSet(stage, stage + 1);
    }

    /** 等待超過 {@code limit} 時取得處理權，原本安排的那一步隨之作廢。 */
    boolean beginIfStalled(final long now, final long limit) {
        final int current = this.stage.get();
        return (current & 1) == 0 && now - this.lastProgress > limit && this.begin(current);
    }

    /** 不論等待哪一步都取得處理權。正在處理時回傳 false。 */
    boolean take() {
        final int current = this.stage.get();
        return (current & 1) == 0 && this.begin(current);
    }
}
