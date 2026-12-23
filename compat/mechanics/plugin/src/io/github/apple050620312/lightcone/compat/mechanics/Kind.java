package io.github.apple050620312.lightcone.compat.mechanics;

/** 情境的比對方式，寫在紀錄檔開頭，由 run.py 解讀。 */
enum Kind {
    /** 每個 tick 都必須相同。 */
    EXACT,
    /** 過程有亂數或非同步載入，只比對最後的結果。 */
    OUTCOME,
    /** 只比對平均值。 */
    STAT,
    /** 機關跨到載入範圍的邊緣，每個 tick 都必須相同。 */
    LOAD_EDGE,
    /** 執行期間區域反覆合併與分割，每個 tick 都必須相同。 */
    REGION
}
