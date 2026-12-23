package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.List;

/**
 * 一格的彙整結果。
 *
 * @param endNanos       這一格結束時取樣的時間
 * @param clippedTicks   結束時間不在 region 第一次與最後一次快照之間，依契約不列入的 tick 數
 * @param clippedNanos   上述 tick 的總耗時
 * @param problem        資料不可信的原因，沒有問題時為 {@code null}
 */
record WindowResult(long endNanos, List<PlayerRow> players, List<RegionRow> regions, long clippedTicks,
                    long clippedNanos, String problem) {
}
