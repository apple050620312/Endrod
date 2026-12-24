package lightcone.plugin;

/**
 * 等待的門檻，單位都是奈秒。
 *
 * @param spinNanos       睡著之前先空轉多久。多數處理函式只有幾微秒，睡著再喚醒反而要數十微秒
 * @param patienceNanos   等權杖超過這個時間就不再讓別人插隊，直接排給等最久的人
 * @param maxPatienceNanos 主機很忙、喚醒執行緒很慢時，上面的時間最多放寬到多久；相同就是不放寬
 * @param probeNanos      多久查一次對方是否卡在鎖上。查一次約一微秒，只在一直沒有進展時才做
 * @param reportNanos     單次等待超過這個時間就輸出一次診斷。查不到擁有者的等待無法自動解開
 * @param closeGraceNanos 關閉伺服器後單次等待的上限，從關閉伺服器與開始等待兩者較晚的時間算起；超過就放棄，不讓卡住的外掛擋住關機
 */
public record GateConfig(long spinNanos, long patienceNanos, long maxPatienceNanos, long probeNanos, long reportNanos, long closeGraceNanos) {

    public static final GateConfig DEFAULT =
        new GateConfig(20_000L, 1_000_000L, 30_000_000L, 5_000_000L, 10_000_000_000L, 5_000_000_000L);

    public GateConfig {
        if (spinNanos < 0 || patienceNanos < 0 || maxPatienceNanos < patienceNanos || probeNanos < 1 || reportNanos < 1 || closeGraceNanos < 0) {
            throw new IllegalArgumentException("等待門檻超出範圍");
        }
    }

    GateConfig withFixedPatience() {
        return new GateConfig(spinNanos, patienceNanos, patienceNanos, probeNanos, reportNanos, closeGraceNanos);
    }

    /**
     * 直接排給睡著的人時，他醒來之前誰都不能用權杖。這個時間裡每個等待的人最多輪到一次，要比叫醒所有人的時間長得多，
     * 否則每次交接都在等人醒來。
     *
     * @param wakeNanos 最近從叫醒到真正醒來要多久
     */
    long patience(int waiting, long wakeNanos) {
        return Math.clamp(4L * waiting * wakeNanos, patienceNanos, maxPatienceNanos);
    }
}
