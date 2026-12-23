package lightcone.region;

/** 世界時間由另一條執行緒推進，區域看到的值可能停留或一次前進好幾格，不可以只用「餘數等於 0」判斷。 */
public final class WorldTime {

    private WorldTime() {}

    /**
     * 從上次檢查到現在，是否經過週期的整數倍。每個 tick 都剛好前進 1 時，結果和「餘數等於 0」相同。
     *
     * @param previous 上次檢查的時間；大於 {@code now} 或小於 0 代表沒有上次，只看目前的值
     */
    public static boolean reached(final long previous, final long now, final long period) {
        if (previous < 0L || previous > now) {
            return now % period == 0L;
        }
        return Math.floorDiv(previous, period) != Math.floorDiv(now, period);
    }
}
