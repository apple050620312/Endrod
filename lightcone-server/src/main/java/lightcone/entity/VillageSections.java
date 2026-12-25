package lightcone.entity;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;

/**
 * 找出比目前分段更靠近村莊的分段。
 *
 * <p>走訪順序和 {@code SectionPos.cube} 相同：先動 x，再動 y，最後動 z。
 * 距離一樣時留下先走到的那一個，結果和原本的串流搜尋相同。
 */
public final class VillageSections {

    private VillageSections() {}

    /** 半徑內最靠近村莊、而且比中心更近的分段。沒有更近的就回傳中心。 */
    public static SectionPos closest(final ServerLevel level, final SectionPos center, final int radius) {
        return closest(center, radius, level::sectionsToVillage);
    }

    static SectionPos closest(final SectionPos center, final int radius, final Distance distance) {
        final int distToVillage = distance.of(center);
        SectionPos best = center;
        int bestDist = Integer.MAX_VALUE;
        final int minX = center.getX() - radius;
        final int minY = center.getY() - radius;
        final int minZ = center.getZ() - radius;
        final int maxX = center.getX() + radius;
        final int maxY = center.getY() + radius;
        final int maxZ = center.getZ() + radius;
        for (int z = minZ; z <= maxZ; z++) {
            for (int y = minY; y <= maxY; y++) {
                for (int x = minX; x <= maxX; x++) {
                    final SectionPos section = SectionPos.of(x, y, z);
                    final int dist = distance.of(section);
                    if (dist < distToVillage && dist < bestDist) {
                        best = section;
                        bestDist = dist;
                    }
                }
            }
        }
        return best;
    }

    @FunctionalInterface
    interface Distance {
        int of(SectionPos section);
    }
}
