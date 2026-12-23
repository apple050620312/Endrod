package lightcone.schedule;

/** 沒有手動指定時，決定用幾條執行緒執行區域。 */
public final class ThreadBudget {

    private ThreadBudget() {}

    /**
     * 保留四分之一給網路、區塊載入與垃圾回收，其餘都用來執行區域。沒有區域可跑的執行緒會休眠，不占 CPU。
     *
     * @param cores 可用的邏輯處理器數
     */
    public static int tickThreads(final int cores) {
        return Math.max(1, cores - Math.max(1, cores / 4));
    }
}
