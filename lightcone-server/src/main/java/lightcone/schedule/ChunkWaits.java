package lightcone.schedule;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** 一個世界裡，外掛正在等哪些區塊載入。通常是空的。 */
public final class ChunkWaits {

    private final ConcurrentHashMap<Long, Integer> waits = new ConcurrentHashMap<>();

    /**
     * 登記一整片，兩端都包含。
     *
     * @return 不再等待，載入完成與載入失敗時都要呼叫；只有第一次有作用
     */
    public Runnable add(final int minX, final int minZ, final int maxX, final int maxZ) {
        this.change(minX, minZ, maxX, maxZ, 1);
        final AtomicBoolean waiting = new AtomicBoolean(true);
        return () -> {
            if (waiting.getAndSet(false)) {
                this.change(minX, minZ, maxX, maxZ, -1);
            }
        };
    }

    private void change(final int minX, final int minZ, final int maxX, final int maxZ, final int by) {
        for (int x = minX; x <= maxX; ++x) {
            for (int z = minZ; z <= maxZ; ++z) {
                this.waits.merge(CoordinateUtils.getChunkKey(x, z), by, (count, change) -> count + change == 0 ? null : count + change);
            }
        }
    }

    public boolean isEmpty() {
        return this.waits.isEmpty();
    }

    public boolean contains(final int chunkX, final int chunkZ) {
        return !this.waits.isEmpty() && this.waits.containsKey(CoordinateUtils.getChunkKey(chunkX, chunkZ));
    }
}
