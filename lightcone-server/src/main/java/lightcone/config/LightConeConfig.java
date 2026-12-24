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
     * @param preciseBorders 區域邊界只看實際的歸屬，緩衝才能小於 5 個區塊
     * @param earlySplit 分割只看合併半徑
     */
    public record Regions(boolean compact, int sectionExponent, int bufferSections, int mergeRadius, int releaseDelayTicks,
                          boolean preciseBorders, boolean earlySplit) {}

    /**
     * 外掛相容層。
     *
     * @param allowUnsupported 允許載入沒有標示支援區域執行緒的外掛，以排隊方式執行
     * @param nativePlugins 不論有沒有標示，都當成支援區域執行緒
     * @param queuedPlugins 不論有沒有標示，都以排隊方式執行
     * @param slowWarningMillis 單次占用超過多久就記錄警告
     * @param partialSearches 標示支援的外掛查詢實體時，範圍碰到別的區域也照常查詢，結果不包含那裡的實體
     * @param sharedMainThread 排隊的外掛一律看到同一條主執行緒，{@code ThreadLocal} 也共用
     * @param legacyScheduler 標示支援區域執行緒的外掛也可以使用 {@code BukkitScheduler}
     * @param directCalls 排隊的外掛直接呼叫伺服器核心的方法時，先換到那個位置的區域
     * @param suggestQueued 標示支援區域執行緒的外掛在錯誤的執行緒存取世界時，建議加進排隊名單
     * @param paperTeleports 排隊的外掛傳送對象時，騎乘、乘客與離線的處理和 Paper 相同
     * @param asyncAccess 排隊的外掛可以在自己的執行緒上讀寫
     * @param adaptiveQueue 主機很忙、執行緒醒得慢時，延後指定下一個輪到誰
     */
    public record Plugins(boolean allowUnsupported, Set<String> nativePlugins, Set<String> queuedPlugins, int slowWarningMillis, boolean partialSearches,
                          boolean sharedMainThread, boolean legacyScheduler, boolean directCalls, boolean suggestQueued, boolean paperTeleports,
                          boolean asyncAccess, boolean adaptiveQueue) {}

    /**
     * 單一區域內的平行計算。
     *
     * @param enabled 總開關
     * @param maxHelpers 輔助執行緒上限；-1 代表依核心數決定
     * @param entityTracker 平行計算實體追蹤
     * @param pathfinding 平行預先計算地面生物的尋路
     */
    public record Parallel(boolean enabled, int maxHelpers, boolean entityTracker, boolean pathfinding) {}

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

    /**
     * 省記憶體。遊戲行為與存檔內容不受影響。
     *
     * @param sharedAdvancements 進度的觸發條件由所有玩家共用，沒有顯示資訊的進度需要時才建立
     * @param compactSections 只有少數幾種方塊的 section 不建立用不到的對照表
     * @param lazyRandomTickIndex 第一次有隨機更新的方塊時才建立索引
     * @param skipUnreadRanges 不登記沒有讀取者的玩家範圍
     * @param trackOfflinePlayers 記錄離線後仍留在記憶體裡的玩家
     * @param lazyContainers 第一次有人用到箱子、木桶、界伏盒時才解析裡面的物品
     */
    public record Memory(boolean sharedAdvancements, boolean compactSections, boolean lazyRandomTickIndex, boolean skipUnreadRanges, boolean trackOfflinePlayers, boolean lazyContainers) {}

    /**
     * 傳送。
     *
     * @param keepScreens 傳送到同一個世界的其他區域時，玩家開著的畫面照原版保留
     */
    public record Travel(boolean keepScreens) {}

    /**
     * 大量生物時的重複計算。結果都和關閉時相同，{@code targetSearch} 的例外見設定說明。
     *
     * @param sectionBoxes 範圍查詢先用連續陣列排除碰不到的實體
     * @param sensorSort 感測附近生物時，每個實體只算一次距離
     * @param targetSearch 找攻擊目標時，只對可能改變結果的對象檢查視線
     * @param brainSteps 先用記憶的有無排除不可能開始的行為
     * @param poiSearch 搜尋床、工作站、鐘時使用固定範圍的表
     */
    public record Entities(boolean sectionBoxes, boolean sensorSort, boolean targetSearch, boolean brainSteps, boolean poiSearch) {}

    private static volatile LightConeConfig instance = new LightConeConfig(new YamlConfiguration());

    public final Regions regions;
    public final Plugins plugins;
    public final Parallel parallel;
    public final Handoff handoff;
    public final Worlds worlds;
    public final Memory memory;
    public final Travel travel;
    public final Entities entities;

    private LightConeConfig(final YamlConfiguration yaml) {
        this.regions = new Regions(
            bool(yaml, "regions.compact", true, "只有完整載入的區塊才影響區域大小。關閉時與 Folia 相同。"),
            integer(yaml, "regions.section-exponent", 1, 0, 8, "section 邊長是 2 的幾次方個區塊。"),
            integer(yaml, "regions.buffer-sections", 1, 1, 16, "完整載入的範圍外，保留幾個 section 當緩衝。越小越容易分開。換算後不到 2 個區塊時會自動提高；precise-borders 關閉時是 5 個區塊。"),
            integer(yaml, "regions.merge-radius", 1, 1, 16, "兩個區域的 section 相距多少以內要合併。"),
            integer(yaml, "regions.release-delay-ticks", 60, 0, 12_000, "區塊離開範圍後，等幾個 tick 才卸下。太短會反覆分合。"),
            bool(yaml, "regions.precise-borders", true, "區域邊界只看區塊實際屬於誰，旁邊沒有區域的位置不會變成隱形牆，已載入的範圍內傳送都當場完成。關閉時照 Folia 的方式多留幾個區塊。"),
            bool(yaml, "regions.early-split", true, "兩邊遠到不會再合併時就分開。關閉時和 Folia 一樣，要多離開一段緩衝的距離才分開。")
        );
        this.plugins = new Plugins(
            bool(yaml, "plugins.allow-unsupported", true, "允許載入沒有標示支援區域執行緒的外掛。這些外掛會排隊執行，同一時間只有一個在跑。"),
            names(yaml, "plugins.native", "確定支援區域執行緒的外掛名稱，不排隊。填錯會造成資料錯誤。"),
            names(yaml, "plugins.queued", "強制排隊的外掛名稱。標示支援卻出問題時使用。"),
            integer(yaml, "plugins.slow-warning-millis", 50, 0, 60_000, "外掛單次執行超過幾毫秒就記錄警告。0 代表不記錄。"),
            bool(yaml, "plugins.partial-searches", true, "標示支援的外掛查詢附近的實體時，範圍碰到別的區域也照常查詢，只是結果不包含那裡的實體，並留下記錄；用「附近沒有」決定要不要生成的外掛可能因此多生成。關閉時和 Folia 一樣丟出例外。"),
            bool(yaml, "plugins.shared-main-thread", true, "排隊的外掛不論在哪個區域執行，都看到同一條主執行緒，ThreadLocal 的內容也共用，和 Paper 相同。關閉時看到的是各區域自己的執行緒，自己記住主執行緒的外掛會出錯。"),
            bool(yaml, "plugins.legacy-scheduler", true, "標示支援區域執行緒的外掛也可以使用 BukkitScheduler，排進去的同步工作會停住其他區域再執行。關閉時和 Folia 相同，呼叫時丟出例外。"),
            bool(yaml, "plugins.direct-core-calls", true, "排隊的外掛可以在任何地方直接呼叫伺服器核心的方法，例如播放粒子、找最近的玩家、引爆。關閉時和 Folia 相同，不在那個位置的區域裡呼叫會出錯，也只找得到同一個區域的玩家。"),
            bool(yaml, "plugins.suggest-queued", true, "標示支援區域執行緒的外掛第一次在錯誤的執行緒讀寫世界時，在主控台說明怎麼處理。只影響訊息。"),
            bool(yaml, "plugins.paper-teleports", true, "排隊的外掛傳送對象時，細節和 Paper 相同：teleportAsync 會讓騎乘中的先下來，載著乘客的玩家不能換世界，已經離線的不觸發事件；玩家因傳送而下來時不會多一次傳送事件。teleportAsync 傳送的當下會停住其他區域。關閉時不停住，但這些情況的結果和 Paper 不同。"),
            bool(yaml, "plugins.async-access", true, "排隊執行的外掛在自己的執行緒或非同步工作裡，可以像在 Paper 上一樣讀寫實體、讀取方塊與修改世界設定。修改方塊、傳送、上下載具、丟出物品、打開或關閉畫面、加入與移除實體仍會丟出例外。標示支援的外掛用 BukkitScheduler 排的非同步工作，以及被排隊外掛的非同步工作呼叫時，也一樣。關閉時和 Folia 一樣，全部丟出例外。"),
            bool(yaml, "plugins.adaptive-queue", true, "主機很忙、執行緒醒得慢時，排隊的外掛先讓醒著的執行緒使用執行權，等得更久才指定給等最久的人，免得每次都在等人醒來。要等多久才指定，會依實際情況從 1 毫秒最多放寬到 30 毫秒。關閉時固定是 1 毫秒。")
        );
        this.parallel = new Parallel(
            bool(yaml, "parallel.enabled", true, "把單一區域內的唯讀計算分給閒置的執行緒。"),
            integer(yaml, "parallel.max-helpers", -1, -1, 256, "輔助執行緒上限。-1 代表依核心數決定。"),
            bool(yaml, "parallel.entity-tracker", true, "平行計算實體追蹤（決定哪些玩家看得到哪些實體）。"),
            bool(yaml, "parallel.pathfinding", true, "處理實體之前，先平行算好這個 tick 很可能用到的尋路。用到時位置、目標或方塊已經改變就重新計算，所以結果與關閉時相同。")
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
        this.memory = new Memory(
            bool(yaml, "memory.shared-advancements", true, "進度與配方的觸發條件由所有玩家共用，用到時才替玩家建立自己的進度。關閉時與 Folia 相同，每位玩家登入時各自建立一份。"),
            bool(yaml, "memory.compact-sections", true, "區塊裡只有少數幾種方塊的 section 不建立用不到的對照表，沒有內容的共用一份。關閉時與 Folia 相同。"),
            bool(yaml, "memory.lazy-random-tick-index", true, "section 裡第一次有會隨機更新的方塊時才建立索引。關閉時與 Folia 相同，載入時就建立。"),
            bool(yaml, "memory.skip-unread-ranges", true, "不登記伺服器沒有讀取的三種玩家範圍。只有直接讀取核心內部類別的外掛可能需要關閉；關閉時與 Folia 相同。"),
            bool(yaml, "memory.track-offline-players", true, "記錄離線後仍留在記憶體裡的玩家，用 /lightcone offline 查看，可以找出沒有釋放玩家的外掛。只記名稱與時間，不會延長玩家物件留在記憶體的時間。"),
            bool(yaml, "memory.lazy-containers", true, "區塊載入時，箱子、木桶與界伏盒的物品先壓縮保留，第一次有人用到才解析，存檔內容不變。關閉時與 Folia 相同，載入時就解析。")
        );
        this.travel = new Travel(
            bool(yaml, "travel.keep-open-screens", true, "玩家傳送到同一個世界的其他區域時，開著的畫面、游標與合成格的物品都照原版保留。關閉時與 Folia 相同，傳送前一律關閉。")
        );
        this.entities = new Entities(
            bool(yaml, "entities.section-boxes", true, "查詢範圍內的實體時，先用連續存放的碰撞範圍排除碰不到的。結果與關閉時相同。"),
            bool(yaml, "entities.sensor-sort", true, "生物感測附近的實體時，每個實體只算一次距離再排序。結果與關閉時相同。"),
            bool(yaml, "entities.target-search", true, "生物找攻擊目標時，只對可能改變結果的對象檢查視線。結果與關閉時相同，只有一種例外：生物因為附近的玩家離開、換世界，或自己被外掛移走而暫停活動時，會沿用先前的視線結果，直到它再次查看那個對象；這段時間中間的方塊改變了，結果可能不同。"),
            bool(yaml, "entities.brain-steps", true, "村民這類生物每個 tick 會嘗試幾十種行為，先用記憶的有無排除不可能開始的。結果與關閉時相同。"),
            bool(yaml, "entities.poi-search", true, "村民搜尋床、工作站與鐘時，用固定大小的表記錄找過的範圍。結果與關閉時相同。")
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
