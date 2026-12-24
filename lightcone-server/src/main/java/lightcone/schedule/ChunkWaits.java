package lightcone.schedule;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import java.util.concurrent.ConcurrentHashMap;

/** 一個世界裡，外掛正在等哪些區塊載入。通常是空的。 */
public final class ChunkWaits {

    private final ConcurrentHashMap<Long, Integer> waits = new ConcurrentHashMap<>();

    /** 必須和 {@link #remove} 成對。 */
    public void add(final int chunkX, final int chunkZ) {
        this.waits.merge(CoordinateUtils.getChunkKey(chunkX, chunkZ), 1, Integer::sum);
    }

    public void remove(final int chunkX, final int chunkZ) {
        this.waits.computeIfPresent(CoordinateUtils.getChunkKey(chunkX, chunkZ), (_, count) -> count == 1 ? null : count - 1);
    }

    /** 登記一整片，兩端都包含。必須和範圍相同的 {@link #removeAll} 成對。 */
    public void addAll(final int minX, final int minZ, final int maxX, final int maxZ) {
        for (int x = minX; x <= maxX; ++x) {
            for (int z = minZ; z <= maxZ; ++z) {
                this.add(x, z);
            }
        }
    }

    public void removeAll(final int minX, final int minZ, final int maxX, final int maxZ) {
        for (int x = minX; x <= maxX; ++x) {
            for (int z = minZ; z <= maxZ; ++z) {
                this.remove(x, z);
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
