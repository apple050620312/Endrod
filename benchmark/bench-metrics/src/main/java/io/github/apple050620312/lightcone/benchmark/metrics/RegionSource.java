package io.github.apple050620312.lightcone.benchmark.metrics;

/**
 * 伺服器 region 結構的唯一入口。region 結構改變時只需要換這個實作。
 *
 * <p>讀不到資料時一律丟出例外，不可以回傳空的結果。</p>
 */
public interface RegionSource {

    /** {@code paper}、{@code folia}、{@code canvas} 或 {@code lightcone}。 */
    String kind();

    /**
     * 目前執行緒正在 tick 的 region，不在 region 內時為 {@link RegionKeys#NONE}。
     * 每位玩家每個 tick 都會呼叫，不可以配置物件或上鎖。
     */
    long currentRegionKey();

    /** 依序拜訪所有 region，由取樣執行緒呼叫，不可以等待 tick 執行緒。 */
    void snapshot(Visitor visitor);

    @FunctionalInterface
    interface Visitor {

        /**
         * @param serverTick 伺服器自己維護的 tick 計數，用來核對事件有沒有漏掉；負數表示沒有提供，不核對
         */
        void visit(long key, long serverTick, int players, int entities, int chunks);
    }
}
