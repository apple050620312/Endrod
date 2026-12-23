package lightcone.config;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.Logger;

/**
 * {@code config/lightcone.yml}。啟動時讀一次，改完要重新啟動。
 *
 * <p>每項功能都能單獨關閉，關閉後的行為和 Folia 相同。
 */
public final class LightConeConfig {

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * 區域切分。
     *
     * @param compact 只有完整載入的區塊才計入切區
     * @param sectionExponent section 邊長是 2 的幾次方個區塊
     * @param bufferSections 完整載入的範圍外，保留幾個 section 當緩衝
     * @param mergeRadius 兩個區域的 section 相距多少以內要合併
     * @param releaseDelayTicks 區塊離開範圍後，等多久才卸下並移出切區
     */
    public record Regions(boolean compact, int sectionExponent, int bufferSections, int mergeRadius, int releaseDelayTicks) {}

    /**
     * 外掛相容層。
     *
     * @param allowUnsupported 允許載入沒有標示支援區域執行緒的外掛，以排隊方式執行
     * @param nativePlugins 不論有沒有標示，都當成支援區域執行緒
     * @param queuedPlugins 不論有沒有標示，都以排隊方式執行
     * @param slowWarningMillis 單次占用超過多久就記錄警告
     */
    public record Plugins(boolean allowUnsupported, Set<String> nativePlugins, Set<String> queuedPlugins, int slowWarningMillis) {}

    /**
     * 單一區域內的平行計算。
     *
     * @param enabled 總開關
     * @param maxHelpers 輔助執行緒上限；-1 代表依核心數決定
     * @param entityTracker 平行計算實體追蹤
     */
    public record Parallel(boolean enabled, int maxHelpers, boolean entityTracker) {}

    /**
     * 移動中的實體跨過區域邊界。
     *
     * @param enabled 關閉時與 Folia 相同：高速移動會停在邊界
     * @param chunkLoadsPerEntity 一個實體每個 tick 最多要求載入幾個區塊
     * @param chunkLoadsPerWorld 一個世界每個 tick 最多為移動中的實體載入幾個區塊
     * @param maxChunksPerMove 投射物一個 tick 內最多前進幾個區塊，其餘留到下一個 tick
     */
    public record Handoff(boolean enabled, int chunkLoadsPerEntity, int chunkLoadsPerWorld, int maxChunksPerMove) {}

    /**
     * 世界管理。
     *
     * @param runtimeChanges 外掛可以在伺服器執行中建立與卸載世界
     */
    public record Worlds(boolean runtimeChanges) {}

    private static volatile LightConeConfig instance = new LightConeConfig(new YamlConfiguration());

    public final Regions regions;
    public final Plugins plugins;
    public final Parallel parallel;
    public final Handoff handoff;
    public final Worlds worlds;

    private LightConeConfig(final YamlConfiguration yaml) {
        this.regions = new Regions(
            bool(yaml, "regions.compact", true, "只有完整載入的區塊才影響區域大小。關閉時與 Folia 相同。"),
            integer(yaml, "regions.section-exponent", 1, 0, 8, "section 邊長是 2 的幾次方個區塊。"),
            integer(yaml, "regions.buffer-sections", 4, 1, 16, "完整載入的範圍外，保留幾個 section 當緩衝。越小越容易分開，太小會影響跨區的遊戲機制。換算後不到 5 個區塊時會自動提高，否則實體會在區域邊界撞上不存在的牆。"),
            integer(yaml, "regions.merge-radius", 1, 1, 16, "兩個區域的 section 相距多少以內要合併。"),
            integer(yaml, "regions.release-delay-ticks", 60, 0, 12_000, "區塊離開範圍後，等幾個 tick 才卸下。太短會反覆分合。")
        );
        this.plugins = new Plugins(
            bool(yaml, "plugins.allow-unsupported", true, "允許載入沒有標示支援區域執行緒的外掛。這些外掛會排隊執行，同一時間只有一個在跑。"),
            names(yaml, "plugins.native", "確定支援區域執行緒的外掛名稱，不排隊。填錯會造成資料錯誤。"),
            names(yaml, "plugins.queued", "強制排隊的外掛名稱。標示支援卻出問題時使用。"),
            integer(yaml, "plugins.slow-warning-millis", 50, 0, 60_000, "外掛單次執行超過幾毫秒就記錄警告。0 代表不記錄。")
        );
        this.parallel = new Parallel(
            bool(yaml, "parallel.enabled", true, "把單一區域內的唯讀計算分給閒置的執行緒。"),
            integer(yaml, "parallel.max-helpers", -1, -1, 256, "輔助執行緒上限。-1 代表依核心數決定。"),
            bool(yaml, "parallel.entity-tracker", true, "平行計算實體追蹤（決定哪些玩家看得到哪些實體）。")
        );
        this.handoff = new Handoff(
            bool(yaml, "handoff.enabled", true, "高速移動的實體可以跨過區域邊界。關閉時與 Folia 相同，會停在邊界。"),
            integer(yaml, "handoff.chunk-loads-per-entity", 8, 1, 1024, "一個實體每個 tick 最多要求載入幾個區塊。"),
            integer(yaml, "handoff.chunk-loads-per-world", 64, 1, 65_536, "一個世界每個 tick 最多為移動中的實體載入幾個區塊。額度用完時，實體會晚一點到。"),
            integer(yaml, "handoff.max-chunks-per-move", 1024, 16, 65_536, "投射物一個 tick 內最多前進幾個區塊，其餘留到下一個 tick。")
        );
        this.worlds = new Worlds(
            bool(yaml, "worlds.runtime-changes", true, "外掛可以在伺服器執行中建立與卸載世界。期間所有區域會停住。關閉時與 Folia 相同，外掛會收到 UnsupportedOperationException。")
        );
    }

    public static LightConeConfig get() {
        return instance;
    }

    /** 讀取設定並把缺少的項目補上預設值。讀取失敗時停止啟動，不可以默默改用預設值。 */
    public static void load(final Path file) {
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            if (Files.exists(file)) {
                yaml.loadFromString(Files.readString(file));
            }
        } catch (final IOException | InvalidConfigurationException ex) {
            throw new IllegalStateException("無法讀取 " + file + "，請修正後再啟動", ex);
        }
        final String before = yaml.saveToString();
        final LightConeConfig loaded = new LightConeConfig(yaml);
        yaml.options().setHeader(List.of("LightCone 設定。改完要重新啟動伺服器。"));
        final String after = yaml.saveToString();
        if (!after.equals(before)) {
            try {
                Files.createDirectories(file.toAbsolutePath().getParent());
                Files.writeString(file, after);
            } catch (final IOException ex) {
                LOGGER.warn("無法寫入 {}，這次仍使用讀到的設定", file, ex);
            }
        }
        instance = loaded;
    }

    private static boolean bool(final YamlConfiguration yaml, final String path, final boolean fallback, final String comment) {
        final Object value = value(yaml, path, fallback, comment);
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw invalid(path, value, "true 或 false");
    }

    private static int integer(final YamlConfiguration yaml, final String path, final int fallback, final int min, final int max, final String comment) {
        final Object value = value(yaml, path, fallback, comment);
        if (value instanceof Integer number && number >= min && number <= max) {
            return number;
        }
        throw invalid(path, value, min + " 到 " + max + " 的整數");
    }

    private static Set<String> names(final YamlConfiguration yaml, final String path, final String comment) {
        final Object value = value(yaml, path, List.of(), comment);
        if (value instanceof List<?> list) {
            return list.stream().map(name -> String.valueOf(name).toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        }
        throw invalid(path, value, "清單");
    }

    private static Object value(final YamlConfiguration yaml, final String path, final Object fallback, final String comment) {
        if (!yaml.isSet(path)) {
            yaml.set(path, fallback);
        }
        yaml.setComments(path, List.of(comment));
        return yaml.get(path);
    }

    private static IllegalStateException invalid(final String path, final Object value, final String expected) {
        return new IllegalStateException("config/lightcone.yml 的 " + path + " 必須是" + expected + "，目前是 " + value);
    }
}
