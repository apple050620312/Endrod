package lightcone.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import net.minecraft.server.level.ServerLevel;

/**
 * 玩家周圍固定持有的工作參照。
 *
 * <p>區塊載入有速率限制，快速移動的玩家可能走到還沒計入切區的位置。只能由玩家所屬的區域執行緒使用。
 */
public final class PlayerRegionHold {

    private static final int RADIUS_CHUNKS = 2;

    private boolean held;
    private int minX;
    private int minZ;
    private int maxX;
    private int maxZ;

    public void update(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!CompactRegions.enabled()) {
            return;
        }
        final int shift = world.moonrise$getRegionChunkShift();
        final int newMinX = (chunkX - RADIUS_CHUNKS) >> shift;
        final int newMinZ = (chunkZ - RADIUS_CHUNKS) >> shift;
        final int newMaxX = (chunkX + RADIUS_CHUNKS) >> shift;
        final int newMaxZ = (chunkZ + RADIUS_CHUNKS) >> shift;
        if (this.held && newMinX == this.minX && newMinZ == this.minZ && newMaxX == this.maxX && newMaxZ == this.maxZ) {
            return;
        }

        // 先新增再移除，中途不會有空窗
        for (int z = newMinZ; z <= newMaxZ; ++z) {
            for (int x = newMinX; x <= newMaxX; ++x) {
                if (!this.contains(x, z)) {
                    RegionReferences.add(world, CoordinateUtils.getChunkKey(x << shift, z << shift));
                }
            }
        }
        if (this.held) {
            for (int z = this.minZ; z <= this.maxZ; ++z) {
                for (int x = this.minX; x <= this.maxX; ++x) {
                    if (x < newMinX || x > newMaxX || z < newMinZ || z > newMaxZ) {
                        RegionReferences.remove(world, CoordinateUtils.getChunkKey(x << shift, z << shift));
                    }
                }
            }
        }

        this.held = true;
        this.minX = newMinX;
        this.minZ = newMinZ;
        this.maxX = newMaxX;
        this.maxZ = newMaxZ;
    }

    public void clear(final ServerLevel world) {
        if (!this.held) {
            return;
        }
        this.held = false;
        final int shift = world.moonrise$getRegionChunkShift();
        for (int z = this.minZ; z <= this.maxZ; ++z) {
            for (int x = this.minX; x <= this.maxX; ++x) {
                RegionReferences.remove(world, CoordinateUtils.getChunkKey(x << shift, z << shift));
            }
        }
    }

    private boolean contains(final int sectionX, final int sectionZ) {
        return this.held && sectionX >= this.minX && sectionX <= this.maxX && sectionZ >= this.minZ && sectionZ <= this.maxZ;
    }
}
