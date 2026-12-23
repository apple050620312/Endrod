package lightcone.parallel;

/**
 * 工作池設定。
 *
 * @param workers             工作者執行緒數；0 代表一律由呼叫者依序執行
 * @param maxWorkersPerRegion 單一區域同時可占用的工作者數，不含呼叫者自己
 * @param targetChunkNanos    每個小包的目標耗時
 * @param minParallelNanos    預估總耗時低於此值就依序執行
 */
public record ParallelConfig(int workers, int maxWorkersPerRegion, long targetChunkNanos, long minParallelNanos) {

    public ParallelConfig {
        if (workers < 0 || maxWorkersPerRegion < 1 || targetChunkNanos < 1 || minParallelNanos < 0) {
            throw new IllegalArgumentException("工作池設定超出範圍");
        }
    }

    /** 預設成本參數；單一區域最多占用四分之三的工作者。 */
    public static ParallelConfig withWorkers(int workers) {
        return new ParallelConfig(workers, Math.max(1, workers - workers / 4), 200_000L, 500_000L);
    }

    /** 每包的項目數；等於 {@code count} 代表不值得平行。 */
    int chunkSize(double nanosPerItem, int count) {
        if (nanosPerItem * count < minParallelNanos) {
            return count;
        }
        return (int) Math.clamp(targetChunkNanos / nanosPerItem, 1.0, count);
    }
}
