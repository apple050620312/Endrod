package lightcone.region;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.configuration.GlobalConfiguration;
import lightcone.config.LightConeConfig;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ServerLevel;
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

    /**
     * 只有不屬於自己的區塊才算邊界，周圍有沒有區域都不影響。關閉時照 Folia 多留幾個區塊，緩衝也不能更小。
     * 第一次使用時固定下來，必須在讀取設定之後。
     */
    public static final boolean PRECISE_BORDERS = enabled() && LightConeConfig.get().regions.preciseBorders();

    /** 同一個區域內的傳送，目的地周圍要有多少區塊屬於自己才當場完成。 */
    private static final int TELEPORT_REACH_CHUNKS = 8;

    private CompactRegions() {}

    public static boolean enabled() {
        return LightConeConfig.get().regions.compact();
    }

    public static int sectionShift(final int foliaShift) {
        final LightConeConfig.Regions config = LightConeConfig.get().regions;
        return config.compact() ? config.sectionExponent() : foliaShift;
    }

    /**
     * 緩衝的 section 數，換算後至少 2 個區塊：方塊更新會碰到 25 格以內的方塊，區塊升級成會執行實體時也要用到周圍
     * 2 個區塊，更小的話連載入都無法完成。{@code precise-borders} 關閉時至少 5 個區塊：碰撞檢查會把 4 個區塊內沒有區域
     * 的位置當成牆，移動時還要多看相鄰的 1 個區塊。
     */
    public static int bufferSections() {
        final LightConeConfig.Regions config = LightConeConfig.get().regions;
        final int minimum = Math.ceilDiv(config.preciseBorders() ? 2 : 5, 1 << config.sectionExponent());
        return Math.max(minimum, config.bufferSections());
    }

    /** 分割時，相距多少 section 以內的留在同一個區域。 */
    public static int splitRadius() {
        final LightConeConfig.Regions config = LightConeConfig.get().regions;
        return config.earlySplit() ? config.mergeRadius() : Math.max(config.mergeRadius(), bufferSections());
    }

    public static int teleportReach(final ServerLevel world) {
        return PRECISE_BORDERS ? BoundaryUpdates.reachableChunks(world, TELEPORT_REACH_CHUNKS) : TELEPORT_REACH_CHUNKS;
    }

    /**
     * 沒有縮小時，玩家和相隔多少個區塊以內、已經載入的區塊一定屬於同一個區域。從 CanvasMC 換過來時，用這個距離判斷在它那裡算不算
     * 離開區域。
     */
    public static int originalReach(final ServerLevel world) {
        return originalReach(world.getWorld().getViewDistance(), GlobalConfiguration.get().threadedRegions.gridExponent);
    }

    /**
     * 玩家周圍載入到視距外一圈。兩邊都還要算進產生區塊時用到的外圍，再加上會合併的距離：各自留的空 section 與合併半徑。
     *
     * @param sectionShift {@code threaded-regions.grid-exponent}
     */
    static int originalReach(final int viewDistance, final int sectionShift) {
        final int shift = Math.clamp(sectionShift, 0, 20); // 再大就超過世界的大小
        return viewDistance + 1 + 2 * ChunkLevel.RADIUS_AROUND_FULL_CHUNK + (2 * Math.max(1, 8 >> shift) + 1 << shift);
    }

    /** 玩家要移動到的位置是否不屬於目前的區域。 */
    public static boolean isOutsideCurrentRegion(final ServerPlayer player, final double x, final double z) {
        return enabled() && !TickThread.isTickThreadFor(player.level(), CoordinateUtils.getChunkCoordinate(x), CoordinateUtils.getChunkCoordinate(z));
    }
}
