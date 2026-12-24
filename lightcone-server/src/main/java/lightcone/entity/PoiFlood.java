package lightcone.entity;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.level.poi.PoiChunk;
import java.util.Optional;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiSection;

/**
 * 搜尋興趣點時，由中心往外擴散的分段。
 *
 * <p>範圍在開始時就固定，所以用位元表記錄走過的分段，也不排入範圍外的分段；取出的順序和原本的佇列相同。
 * 同一個區塊的分段只查一次區塊表。
 */
public final class PoiFlood {

    /** 超過這個數量就用原本的做法，避免一次配置太大的陣列。 */
    private static final int MAX_SECTIONS = 1 << 15;

    private final int minX;
    private final int minY;
    private final int minZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final long[] seen;
    private final short[] queue;
    private final PoiChunk[] columns;
    private int head;
    private int tail;

    private PoiFlood(final int minX, final int minY, final int minZ, final int sizeX, final int sizeY, final int sizeZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        final int size = sizeX * sizeY * sizeZ;
        this.seen = new long[(size + 63) >> 6];
        this.queue = new short[size];
        this.columns = new PoiChunk[sizeX * sizeZ];
    }

    /** 範圍包含上下限，中心必須在範圍內。回傳 {@code null} 代表要用原本的做法。 */
    public static PoiFlood create(
        final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ,
        final int centerX, final int centerY, final int centerZ
    ) {
        final long sizeX = maxX - (long)minX + 1L;
        final long sizeY = maxY - (long)minY + 1L;
        final long sizeZ = maxZ - (long)minZ + 1L;
        if (!EntitySwitches.poiSearch || sizeX <= 0L || sizeZ <= 0L || sizeX > MAX_SECTIONS || sizeZ > MAX_SECTIONS || sizeX * sizeY * sizeZ > MAX_SECTIONS) {
            return null;
        }
        final PoiFlood flood = new PoiFlood(minX, minY, minZ, (int)sizeX, (int)sizeY, (int)sizeZ);
        flood.add(centerX - minX, centerY - minY, centerZ - minZ);
        return flood;
    }

    public boolean isEmpty() {
        return this.head == this.tail;
    }

    public long next() {
        final int index = this.queue[this.head++];
        final int y = index % this.sizeY;
        final int column = index / this.sizeY;
        return CoordinateUtils.getChunkSectionKey(this.minX + column % this.sizeX, this.minY + y, this.minZ + column / this.sizeX);
    }

    /** 排入相鄰的六個分段；順序決定同樣距離的興趣點誰先被檢查，必須和原本的三層迴圈相同。 */
    public void addNeighbours(final int sectionX, final int sectionY, final int sectionZ) {
        final int x = sectionX - this.minX;
        final int y = sectionY - this.minY;
        final int z = sectionZ - this.minZ;
        this.add(x, y, z - 1);
        this.add(x - 1, y, z);
        this.add(x, y - 1, z);
        this.add(x, y + 1, z);
        this.add(x + 1, y, z);
        this.add(x, y, z + 1);
    }

    private void add(final int x, final int y, final int z) {
        if (x < 0 || x >= this.sizeX || y < 0 || y >= this.sizeY || z < 0 || z >= this.sizeZ) {
            return;
        }
        final int index = (z * this.sizeX + x) * this.sizeY + y;
        final long bit = 1L << index;
        if ((this.seen[index >> 6] & bit) == 0L) {
            this.seen[index >> 6] |= bit;
            this.queue[this.tail++] = (short)index;
        }
    }

    /** 和 {@link PoiManager#lightcone$search} 的結果相同，包括載入還沒載入的區塊。 */
    public Optional<PoiSection> section(final PoiManager manager, final long key, final boolean load) {
        final int x = CoordinateUtils.getChunkSectionX(key);
        final int z = CoordinateUtils.getChunkSectionZ(key);
        final int index = (z - this.minZ) * this.sizeX + x - this.minX;
        final PoiChunk column = this.columns[index];
        if (column != null) {
            return column.getSectionForVanilla(CoordinateUtils.getChunkSectionY(key));
        }
        final Optional<PoiSection> section = manager.lightcone$search(key, load);
        if (load) {
            this.columns[index] = manager.lightcone$loadedColumn(x, z);
        }
        return section;
    }
}
