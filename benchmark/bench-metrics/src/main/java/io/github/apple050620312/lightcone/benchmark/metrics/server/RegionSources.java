package io.github.apple050620312.lightcone.benchmark.metrics.server;

import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSourceException;
import java.util.List;
import java.util.Map;
import org.bukkit.Server;
import org.bukkit.World;

/** 依伺服器種類選擇 {@link RegionSource}，並在啟動時檢查需要的內部成員。 */
final class RegionSources {

    /** 分區伺服器的 brand 與契約裡的種類。要支援新的 region 結構時在 {@link #threaded} 換實作。 */
    private static final Map<String, String> KINDS =
        Map.of("papermc:folia", "folia", "canvasmc:canvas", "canvas", "lightcone:lightcone", "lightcone");

    private RegionSources() {
    }

    static RegionSource create(final Server server, final String brand, final List<World> worlds) {
        // 只看類別存不存在；沒有這個類別的伺服器完全不會碰到 FoliaHandles
        return hasRegions() ? threaded(brand, worlds) : new PaperRegionSource(server, worlds);
    }

    static RegionSource threaded(final String brand, final List<?> worlds) {
        final String kind = KINDS.get(brand);
        if (kind == null) {
            throw new RegionSourceException("不支援的分區伺服器：" + brand, null);
        }
        try {
            final RegionSource source = new FoliaRegionSource(kind, worlds);
            // 實際讀一次，確認簽章相符。這時候可能還沒有任何 region，所以不檢查數量
            source.snapshot((key, serverTick, players, entities, chunks) -> { });
            source.currentRegionKey();
            return source;
        } catch (final LinkageError e) {
            final Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new RegionSourceException("找不到 region 的內部成員：" + cause, cause);
        }
    }

    private static boolean hasRegions() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false,
                RegionSources.class.getClassLoader());
            return true;
        } catch (final ClassNotFoundException e) {
            return false;
        }
    }
}
