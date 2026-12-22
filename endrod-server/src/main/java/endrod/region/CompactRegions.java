package endrod.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import endrod.config.EndrodConfig;
import net.minecraft.server.level.ServerPlayer;

/**
 * 縮小區域：只有完整載入的區塊與工作參照才計入切區。
 *
 * <p>關閉時，分組器參數與登記時機都和 Folia 相同。
 */
public final class CompactRegions {

    /** 區域少於這個 section 數就不檢查分割。 */
    public static final int MIN_SECTIONS_FOR_SPLIT_CHECK = 8;
    /** 空的 section 超過這個比例才檢查分割。設為 0：累積到一定比例才檢查，會讓大區域很晚才分開。 */
    public static final double MAX_DEAD_SECTION_FRACTION = 0.0;

    private static final int MIN_BUFFER_CHUNKS = 2;

    private CompactRegions() {}

    public static boolean enabled() {
        return EndrodConfig.get().regions.compact();
    }

    public static int sectionShift(final int foliaShift) {
        final EndrodConfig.Regions config = EndrodConfig.get().regions;
        return config.compact() ? config.sectionExponent() : foliaShift;
    }

    /**
     * 緩衝的 section 數。載入到實體 tick 等級時，要求周圍 2 個區塊都屬於同一個區域，
     * 緩衝更小的話，載入工作會一直重新排隊而無法完成。
     */
    public static int bufferSections() {
        final EndrodConfig.Regions config = EndrodConfig.get().regions;
        final int minimum = Math.ceilDiv(MIN_BUFFER_CHUNKS, 1 << config.sectionExponent());
        return Math.max(minimum, config.bufferSections());
    }

    /** 玩家要移動到的位置是否不屬於目前的區域。 */
    public static boolean isOutsideCurrentRegion(final ServerPlayer player, final double x, final double z) {
        return enabled() && !TickThread.isTickThreadFor(player.level(), CoordinateUtils.getChunkCoordinate(x), CoordinateUtils.getChunkCoordinate(z));
    }
}
