package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.Arrays;

/** {@code regions.ndjson} 一行裡和格編號無關的部分。每個樣本是一個 tick 的耗時（奈秒）。 */
record RegionRow(long regionKey, long ticks, long nanos, int players, int entities, int chunks, long[] samples,
                 boolean isNew, boolean isGone) {

    long[] sortedSamples() {
        final long[] sorted = this.samples.clone();
        Arrays.sort(sorted);
        return sorted;
    }

    /** nearest-rank：第 ⌈p ÷ 100 × n⌉ 個。 */
    static long percentile(final long[] sorted, final int percent) {
        return sorted[(int) (((long) percent * sorted.length + 99L) / 100L) - 1];
    }

    /** 沒有樣本或沒有觀測時間時為 {@code null}。 */
    Double util() {
        if (this.samples.length == 0 || this.nanos <= 0L) {
            return null;
        }
        long sum = 0L;
        for (final long sample : this.samples) {
            sum += sample;
        }
        return Math.min(1.0, (double) sum / (double) this.nanos);
    }
}
