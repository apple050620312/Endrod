package lightcone.region;

import java.util.concurrent.atomic.LongAdder;

/** 區域切分的累計次數，從伺服器啟動開始計算。任何執行緒都可以讀寫。 */
public final class RegionCounters {

    /** 一個區域併入另一個區域的次數。 */
    public static final LongAdder MERGES = new LongAdder();
    /** 一個區域分成數個區域的次數。 */
    public static final LongAdder SPLITS = new LongAdder();
    /** 分割時找不到所屬區域、改放到其他區域的資料筆數。正常情況應該是 0。 */
    public static final LongAdder SPLIT_FALLBACKS = new LongAdder();
    /** 分割時載具與乘客會落在不同區域，因此解除的乘坐數。正常情況應該是 0。 */
    public static final LongAdder SEPARATED_RIDERS = new LongAdder();

    /** 區塊降級後，成功卸下資料並移出切區的次數。 */
    public static final LongAdder RELEASES = new LongAdder();
    /** 區塊降級後暫時不能移出切區、稍後重試的次數。同一個區塊可能重試多次。 */
    public static final LongAdder RELEASE_RETRIES = new LongAdder();

    private RegionCounters() {}
}
