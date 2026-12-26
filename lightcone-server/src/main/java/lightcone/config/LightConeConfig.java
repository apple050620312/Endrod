package lightcone.config;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import lightcone.compat.CanvasOptions;
import lightcone.compat.CanvasSettings;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.Nullable;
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
     * @param skipFailedTasks 核心排定的工作碰到別的區域時只放棄那一件
     * @param earlyChunkTasks 外掛在等區塊載入時，在 tick 之間就執行那個區域的區塊工作
     * @param waitForChunks 動作範圍超出目前的區域時，先載入整個範圍再執行
     * @param tasksBetweenTicks 玩家的操作與區域的工作不等下一個 tick；{@code null} 是由排程方式決定
     */
    public record Regions(boolean compact, int sectionExponent, int bufferSections, int mergeRadius, int releaseDelayTicks,
                          boolean preciseBorders, boolean earlySplit, boolean skipFailedTasks, boolean earlyChunkTasks, boolean waitForChunks,
                          @Nullable Boolean tasksBetweenTicks) {

        /** @param affinity {@code paper-global.yml} 選的是 CanvasMC 的 {@code AFFINITY}，它本來就會這樣做 */
        public boolean runsTasksBetweenTicks(final boolean affinity) {
            return this.tasksBetweenTicks == null ? affinity : this.tasksBetweenTicks;
        }
    }

    /**
     * 外掛相容層。
     *
     * @param allowUnsupported 允許載入沒有標示支援區域執行緒的外掛，以排隊方式執行
     * @param nativePlugins 不論有沒有標示，都當成支援區域執行緒
     * @param queuedPlugins 不論有沒有標示，都以排隊方式執行
     * @param queueKnown 標示支援區域執行緒、但已知直接執行會少做事或出錯的外掛，也以排隊方式執行
     * @param slowWarningMillis 單次占用超過多久就記錄警告
     * @param partialSearches 標示支援的外掛查詢實體時，範圍碰到別的區域也照常查詢，結果不包含那裡的實體
     * @param sharedMainThread 排隊的外掛一律看到同一條主執行緒，{@code ThreadLocal} 也共用
     * @param legacyScheduler 標示支援區域執行緒的外掛也可以使用 {@code BukkitScheduler}
     * @param directCalls 排隊的外掛直接呼叫伺服器核心的方法時，先換到那個位置的區域
     * @param suggestQueued 標示支援區域執行緒的外掛在錯誤的執行緒存取世界時，建議加進排隊名單
     * @param borrowRegions 標示支援區域執行緒的外掛在錯誤的執行緒存取世界時，暫時停住其他區域讓它做完
     * @param paperTeleports 排隊的外掛傳送對象時，騎乘、乘客與離線的處理和 Paper 相同
     * @param paperOwnership 排隊的外掛詢問某個位置或實體歸不歸目前的執行緒管時，和 Paper 的主執行緒一樣都回答是
     * @param stoppingAccess 關閉伺服器時停用的外掛可以存取所有區域與全域的資料，要求下一個 tick 執行的工作當場做完
     * @param asyncAccess 排隊的外掛可以在自己的執行緒上讀寫
     * @param adaptiveQueue 主機很忙、執行緒醒得慢時，延後指定下一個輪到誰
     * @param foliaBrand 外掛查詢品牌相容時承認 Folia
     * @param worldMetadata 任何執行緒都可以存取世界的 metadata
     * @param defaultPermissions 預設為 true 的權限也登記給一般玩家
     * @param blockEntityCount 可以查詢會執行的方塊實體數量
     * @param ownedChunkCallbacks 在別的執行緒要區塊時，接在後面的動作在擁有區塊的執行緒執行
     * @param syncTaskLimitMillis 所有外掛每 tick 的同步工作合計最多做幾毫秒，其餘延後；0 代表不限制
     * @param regionTurns 停住所有區域之後，先讓每個區域各走完一個 tick，才開始下一個全域 tick
     * @param canvasApi 提供 Canvas 的外掛 API，並承認 {@code canvas-supported} 標示
     * @param blockStateSnapshots {@code Block.getState()} 給方塊實體的副本，不是本體
     */
    public record Plugins(boolean allowUnsupported, Set<String> nativePlugins, Set<String> queuedPlugins, boolean queueKnown, int slowWarningMillis, boolean partialSearches,
                          boolean sharedMainThread, boolean legacyScheduler, boolean directCalls, boolean suggestQueued, boolean borrowRegions, boolean paperTeleports, boolean paperOwnership, boolean stoppingAccess,
                          boolean asyncAccess, boolean adaptiveQueue,
                          boolean foliaBrand, boolean worldMetadata, boolean defaultPermissions, boolean blockEntityCount, boolean ownedChunkCallbacks, int syncTaskLimitMillis, boolean regionTurns, boolean canvasApi, boolean blockStateSnapshots) {}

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
     * @param stopToCreate 標示支援的外掛建立世界時也停住所有區域
     */
    public record Worlds(boolean runtimeChanges, boolean stopToCreate) {}

    /**
     * 省記憶體。遊戲行為與存檔內容不受影響。
     *
     * @param sharedAdvancements 進度的觸發條件由所有玩家共用，沒有顯示資訊的進度需要時才建立
     * @param compactSections 只有少數幾種方塊的 section 不建立用不到的對照表
     * @param lazyRandomTickIndex 第一次有隨機更新的方塊時才建立索引
     * @param skipUnreadRanges 不登記沒有讀取者的玩家範圍
     * @param trackOfflinePlayers 記錄離線後仍留在記憶體裡的玩家
     * @param lazyContainers 第一次有人用到箱子、木桶、界伏盒時才解析裡面的物品
     * @param releaseRetiredTasks 實體消失後放掉排在它身上、不會再執行的工作
     */
    public record Memory(boolean sharedAdvancements, boolean compactSections, boolean lazyRandomTickIndex, boolean skipUnreadRanges, boolean trackOfflinePlayers, boolean lazyContainers, boolean releaseRetiredTasks) {}

    /**
     * 傳送。
     *
     * @param keepScreens 傳送到同一個世界的其他區域時，玩家開著的畫面照原版保留
     * @param paperRespawn 死亡後重生時重設的狀態與觸發的事件和 Paper 相同
     * @param loadingScreen 傳送到遠處或別的世界時，一離開原地就顯示載入畫面
     */
    public record Travel(boolean keepScreens, boolean paperRespawn, boolean loadingScreen) {}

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

    /**
     * 時間。
     *
     * @param clocksCatchUp 日夜時鐘和遊戲時間補上相同的刻數
     */
    public record Time(boolean clocksCatchUp) {}

    /**
     * 指令。
     *
     * @param keepRotation 傳送指令沒有指定方向時保留原本的方向
     * @param restart 重新啟動的指令，全部存檔後才結束程序
     * @param blockAndProxiedSenders 所有外掛都可以用方塊與代理發送者執行指令
     * @param commandBlocks 指令方塊與指令方塊礦車會執行指令
     * @param functions 資料包可以自己執行函式
     * @param waitForTargets 對象在別的區域時，停住所有區域當場做完；否則交給對象所在的區域執行，見 {@link lightcone.command.CommandTargets}
     */
    public record Commands(boolean keepRotation, boolean restart, boolean blockAndProxiedSenders, boolean commandBlocks, boolean functions, boolean waitForTargets) {}

    /**
     * 避免整台伺服器停止的修正。
     *
     * @param playersMovedWhileTracked 走訪附近玩家時，清單可以變短
     * @param playersLeavingWhileTracked 追蹤事件把玩家或實體移走時，不再送出生成封包
     * @param misplacedEntities 把座標不屬於所在區域的實體拉回登記的區塊
     * @param delayTeleports 實體正在加入或移出區塊時，等這次操作做完再傳送
     * @param verifyArrivals 抵達時核對座標與載具，玩家離開後才發生的錯誤只記錄
     * @param rejectForeignMoves 不屬於目前執行緒的實體不可以被改位置，見 {@link lightcone.region.ForeignMoves}
     * @param finishRegionChanges 區域合併與分割時碰到錯誤仍要做完，見 {@link lightcone.region.RegionBookkeeping}
     * @param keepCoreParts 外掛換掉伺服器的排程器時，核心仍用自己的，見 {@link lightcone.plugin.CoreParts}
     */
    public record CrashProtection(boolean playersMovedWhileTracked, boolean playersLeavingWhileTracked, boolean misplacedEntities,
                                  boolean delayTeleports, boolean verifyArrivals, boolean rejectForeignMoves,
                                  boolean finishRegionChanges, boolean keepCoreParts) {}

    /**
     * 存檔。
     *
     * @param autosaveSharedData 定期儲存整個世界共用的資料
     * @param protectSharedData 讀不出來的共用資料先備份再寫入，寫入失敗時下次再試
     * @param protectPlayerData 玩家資料讀不出來時拒絕登入，進度與統計先備份再寫入
     * @param loadWithoutLock 讀取共用資料時不持有快取的鎖
     * @param fastShutdown 關閉伺服器時用全部的核心壓縮區塊，並同時等待全部的檔案寫入硬碟
     * @param playersFirst 關閉伺服器時先存玩家再存區塊
     */
    public record Saving(boolean autosaveSharedData, boolean protectSharedData, boolean protectPlayerData, boolean loadWithoutLock,
                         boolean fastShutdown, boolean playersFirst, boolean saveAllByRegion) {}

    /**
     * 執行區域的執行緒。
     *
     * @param useMoreCores 沒有指定執行緒數時，用四分之三的核心執行區域
     * @param honorCatchupTicks {@code misc.catchup-ticks} 有作用
     */
    public record Threads(boolean useMoreCores, boolean honorCatchupTicks) {}

    /**
     * 連線。
     *
     * @param honorPlayerShuffle {@code settings.player-shuffle} 有作用
     * @param joinsPerTick {@code misc.max-joins-per-tick} 是每 tick 的人數，不是同時登入中的人數
     * @param joinPosition 剛進服時從伺服器放玩家的位置開始檢查移動
     */
    public record Connections(boolean honorPlayerShuffle, boolean joinsPerTick, boolean joinPosition) {}

    /**
     * 和用戶端之間的封包。
     *
     * @param lenientKeepalive 連線確認的回應順序不對、重複或晚到時不斷線
     * @param filterVelocity 只送用戶端用得到的速度封包
     */
    public record Network(boolean lenientKeepalive, boolean filterVelocity) {}

    /**
     * Folia 不會觸發的事件。
     *
     * @param nativePlugins 標示支援區域執行緒的外掛也收得到，不是只有排隊執行的外掛
     * @param checkUnheard 在錯誤的執行緒觸發沒有人監聽的事件時也丟出例外
     */
    public record Events(boolean preLogin, boolean spawnLocation, boolean conversations, boolean syncChat, boolean nativePlugins, boolean checkUnheard) {}

    /**
     * 伺服器管理協定。
     *
     * @param runRequests 在全域區域執行請求
     */
    public record ManagementServer(boolean runRequests) {}

    /**
     * 從其他伺服器換過來。
     *
     * @param canvasConfig 沒有明確設定的項目照 CanvasMC 的設定檔
     * @param canvasData 保留 CanvasMC 存在世界資料夾裡的資料
     * @param fromCanvas 有 CanvasMC 的設定檔，是從 CanvasMC 換過來的伺服器
     */
    public record Compat(boolean canvasConfig, boolean canvasData, boolean fromCanvas) {

        /** 關閉某個項目時照 CanvasMC 的做法，不是照 Folia。兩者不同的地方才需要問。 */
        public boolean likeCanvas() {
            return this.canvasConfig && this.fromCanvas;
        }
    }

    private static final String WORLDS = "world-settings";

    private static volatile LightConeConfig instance = new LightConeConfig(new YamlConfiguration(), null);
    /** 外掛每次讀取方塊都會用到，所以另外放一份。 */
    private static boolean blockStateSnapshots = instance.plugins.blockStateSnapshots();

    public final Regions regions;
    public final Compat compat;
    public final Plugins plugins;
    public final Parallel parallel;
    public final Handoff handoff;
    public final Worlds worlds;
    public final Memory memory;
    public final Travel travel;
    public final Entities entities;
    public final Time time;
    public final Commands commands;
    public final CrashProtection crashProtection;
    public final Saving saving;
    public final Threads threads;
    public final Connections connections;
    public final Network network;
    public final Events events;
    public final ManagementServer managementServer;
    private final YamlConfiguration yaml; // 讀完就不再修改，執行中建立的世界也從這裡讀

    /** @param canvasFile CanvasMC 的設定檔；null 代表不讀 */
    private LightConeConfig(final YamlConfiguration yaml, final @Nullable Path canvasFile) {
        this.yaml = yaml;
        this.compat = new Compat(
            bool(yaml, "compat.canvas-config", true, "資料夾裡有 CanvasMC 的 config/canvas-server.yml 時，這裡設為 auto 的項目照它的設定，從 CanvasMC 換過來的外掛才會和原本一樣運作。只讀取，不會改動那個檔案。換過來會少掉的功能會在啟動時逐項列在主控台；木桶或終界箱設成超過 3 列時會停止啟動，避免多出來的物品消失。關閉時完全不看。"),
            bool(yaml, "compat.canvas-data", true, "從 CanvasMC 換過來時，保留它存在世界資料夾裡的資料，換回去時才讀得到。離線玩家還在飛的終界珍珠會在登入時讀進來，之後和原版一樣存在玩家的存檔；每個世界的視距與模擬距離會照著用，並原樣留著；spigot.yml 有指定數字的世界照 spigot.yml。關閉時不讀也不寫這些資料，換回 CanvasMC 時，每個世界的出生點與難度會被它重設。"),
            canvasFile != null && Files.exists(canvasFile)
        );
        final CanvasSettings canvas = this.compat.canvasConfig() && canvasFile != null ? CanvasSettings.open(canvasFile) : CanvasSettings.NONE;
        final boolean announce = canvasFile != null; // 還沒讀檔時不說
        CanvasOptions.checkContainers(canvas, "config/lightcone.yml"); // 還沒有寫入任何檔案
        canvas.warnIfBroken();
        if (this.compat.canvasConfig() && this.compat.fromCanvas()) {
            final CanvasSettings worlds = CanvasSettings.read(canvasFile.resolveSibling(CanvasOptions.WORLDS_FILE_NAME));
            if (canvas.present() || worlds.present()) { // 其中一個壞掉時，另一個照樣說明
                CanvasOptions.describe(canvas, worlds).forEach(LOGGER::info);
            }
        }
        final CanvasDefaults auto = new CanvasDefaults(yaml, this.compat.likeCanvas());
        this.regions = new Regions(
            auto.read("regions.compact", "true 是只有完整載入的區塊才影響區域大小，區域比較小，玩家比較不會擠在同一個區域。false 與 Folia 相同。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同：外掛直接讀寫幾百格外的位置時，那裡在原本的大小裡仍屬於同一個區域，縮小之後可能就不是了。"),
            integer(yaml, "regions.section-exponent", 1, 0, 8, "section 邊長是 2 的幾次方個區塊。"),
            integer(yaml, "regions.buffer-sections", 1, 1, 16, "完整載入的範圍外，保留幾個 section 當緩衝。越小越容易分開。換算後不到 2 個區塊時會自動提高；precise-borders 關閉時是 5 個區塊。"),
            integer(yaml, "regions.merge-radius", 1, 1, 16, "兩個區域的 section 相距多少以內要合併。"),
            integer(yaml, "regions.release-delay-ticks", 60, 0, 12_000, "區塊離開範圍後，等幾個 tick 才卸下。太短會反覆分合。"),
            bool(yaml, "regions.precise-borders", true, "區域邊界只看區塊實際屬於誰，旁邊沒有區域的位置不會變成隱形牆，已載入的範圍內傳送都當場完成。關閉時照 Folia 的方式多留幾個區塊。"),
            bool(yaml, "regions.early-split", true, "兩邊遠到不會再合併時就分開。關閉時和 Folia 一樣，要多離開一段緩衝的距離才分開。"),
            bool(yaml, "regions.skip-failed-tasks", true, "伺服器排定的工作碰到別的區域時，記錄後只放棄那一件；登入與傳送做到一半時會收拾好，必要時請玩家重新連線。關閉時和 Folia 相同，整台伺服器會停止。"),
            bool(yaml, "regions.early-chunk-tasks", true, "外掛等待區塊載入時，在兩個 tick 之間就處理那個區塊，和 Paper 相同。沒有外掛在等的時候不影響排程。關閉時與 Folia 相同，每個區塊要等大約三個 tick。只在伺服器啟動時讀取。"),
            bool(yaml, "regions.wait-for-chunks", true, "結構方塊與拼圖方塊的範圍超出目前的區域時，先載入整個範圍再執行，會晚幾個 tick。關閉時和 Folia 相同，立刻執行，範圍太遠時會失敗。"),
            optional(yaml, "regions.tasks-between-ticks", "玩家的操作（移動、點擊、攻擊等）與區域的工作一到就處理，不等下一個 tick。true 和 Paper、CanvasMC 相同；false 與 Folia 相同，每個操作平均多等 25 毫秒，傳送與載入區塊要多等幾個 tick。auto 看 paper-global.yml 的 threaded-regions.scheduler：從 CanvasMC 帶過來的 AFFINITY 是 true，EDF 是 false；WORK_STEALING 本來就會這樣做，不受影響。只在伺服器啟動時讀取。")
        );
        this.plugins = new Plugins(
            bool(yaml, "plugins.allow-unsupported", true, "允許載入沒有標示支援區域執行緒的外掛。這些外掛會排隊執行，同一時間只有一個在跑。"),
            names(yaml, "plugins.native", "確定支援區域執行緒的外掛名稱，不排隊。填錯會造成資料錯誤。"),
            names(yaml, "plugins.queued", "強制排隊的外掛名稱。標示支援卻出問題時使用。"),
            auto.read("plugins.queue-known", "已經測出標示支援區域執行緒、直接執行時卻會少做事或出錯的外掛，true 是自動改成排隊執行，結果和 Paper 相同，啟動時主控台會列出是哪些外掛與原因；寫在 native 的外掛不受影響。false 是照外掛自己的標示直接執行。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。"),
            integer(yaml, "plugins.slow-warning-millis", 50, 0, 60_000, "外掛單次執行超過幾毫秒就記錄警告。0 代表不記錄。"),
            bool(yaml, "plugins.partial-searches", true, "標示支援的外掛查詢附近的實體時，範圍碰到別的區域也照常查詢，只是結果不包含那裡的實體，並留下記錄；用「附近沒有」決定要不要生成的外掛可能因此多生成。關閉時和 Folia 一樣丟出例外。"),
            bool(yaml, "plugins.shared-main-thread", true, "排隊的外掛不論在哪個區域執行，都看到同一條主執行緒，ThreadLocal 的內容也共用，和 Paper 相同。關閉時看到的是各區域自己的執行緒，自己記住主執行緒的外掛會出錯。"),
            auto.read("plugins.legacy-scheduler", "標示支援區域執行緒的外掛也可以使用 BukkitScheduler，排進去的同步工作會停住其他區域再執行。false 和 Folia 相同，呼叫時丟出例外。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同，外掛準備的替代做法才會照常執行。"),
            bool(yaml, "plugins.direct-core-calls", true, "排隊的外掛可以在任何地方直接呼叫伺服器核心的方法，例如播放粒子、找最近的玩家、引爆。關閉時和 Folia 相同，不在那個位置的區域裡呼叫會出錯，也只找得到同一個區域的玩家。"),
            bool(yaml, "plugins.suggest-queued", true, "標示支援區域執行緒的外掛第一次在錯誤的執行緒讀寫世界時，在主控台說明怎麼處理。只影響訊息。"),
            auto.read("plugins.borrow-regions", !this.regions.compact(), "true 是標示支援區域執行緒的外掛在錯誤的執行緒讀寫世界時，暫時停住其他區域讓它做完。外掛第一次這樣做時可能仍會看到一次例外，之後它的工作會和排隊的外掛輪流執行；想避免第一次的例外，就把它加進 queued。外掛存取之後如果又等別的區域做完某件事，所有區域會一起停到它放棄為止，主控台會說明是哪個外掛；改成 false 可以避免。false 和 Folia 相同，每次都丟出例外。auto 平常是 true；從 CanvasMC 換過來、而且 regions.compact 是 false 時是 false，和原本相同。"),
            bool(yaml, "plugins.paper-teleports", true, "排隊的外掛傳送對象時，細節和 Paper 相同：teleportAsync 會讓騎乘中的先下來，載著乘客的玩家不能換世界，已經離線的不觸發事件；玩家因傳送而下來時不會多一次傳送事件。teleportAsync 傳送的當下會停住其他區域。關閉時不停住，但這些情況的結果和 Paper 不同。"),
            bool(yaml, "plugins.paper-ownership", true, "排隊的外掛輪到自己執行時，用 isOwnedByCurrentRegion 或 isGlobalTickThread 詢問都會得到「是」，和 Paper 的主執行緒相同；有些外掛得到「否」就不做事。關閉時得到真正的答案，別的區域的玩家與位置是「否」。"),
            bool(yaml, "plugins.stopping-access", true, "關閉伺服器、停用外掛的時候，標示支援的外掛也和在 Paper 上一樣可以存取所有區域與全域的資料，不論哪一種外掛，停用時要求下一個 tick 執行的工作和 teleportAsync 都當場做完。這時所有區域都已經停止，不會有別人同時存取。關閉時與 Folia 相同，外掛停用時排的工作會被拒絕或不會執行，可能來不及存檔。"),
            bool(yaml, "plugins.async-access", true, "排隊執行的外掛在自己的執行緒或非同步工作裡，可以像在 Paper 上一樣讀寫實體、讀取方塊與修改世界設定。修改方塊、傳送、上下載具、丟出物品、打開或關閉畫面、加入與移除實體仍會丟出例外。標示支援的外掛用 BukkitScheduler 排的非同步工作，以及被排隊外掛的非同步工作呼叫時，也一樣。關閉時和 Folia 一樣，全部丟出例外。"),
            bool(yaml, "plugins.adaptive-queue", true, "主機很忙、執行緒醒得慢時，排隊的外掛先讓醒著的執行緒使用執行權，等得更久才指定給等最久的人，免得每次都在等人醒來。要等多久才指定，會依實際情況從 1 毫秒最多放寬到 30 毫秒。關閉時固定是 1 毫秒。"),
            bool(yaml, "plugins.folia-brand", true, "外掛詢問伺服器是否和 Folia 相容時回答是，這類外掛才會使用支援多區域的寫法。關閉時不承認，和沿用 Folia 但改了名稱的伺服器相同。"),
            bool(yaml, "plugins.world-metadata", true, "外掛可以在任何執行緒讀寫世界的 metadata。關閉時與 Folia 相同，只有全域區域可以，在玩家或方塊的事件裡使用會丟出例外。"),
            auto.read("plugins.default-permissions", "外掛宣告為所有人都有的權限，也登記給一般玩家。關閉時與 Folia 相同，執行中才加入的這類權限只登記給管理員，一般玩家收不到它的子權限。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。"),
            bool(yaml, "plugins.block-entity-count", true, "外掛可以查詢世界裡會執行的方塊實體（熔爐、漏斗等）數量，結果是接近的數字。關閉時與 Folia 相同，查詢會丟出例外。"),
            bool(yaml, "plugins.owned-chunk-callbacks", true, "外掛在別的執行緒用 getChunkAtAsync 要區塊時，接在後面的動作（thenAccept、thenApply、whenComplete 等）在擁有那個區塊的執行緒執行。關閉時與 Folia 相同，區塊剛好先載入完成時，動作會在外掛自己的執行緒執行，讀取方塊會失敗。"),
            integer(yaml, "plugins.sync-task-limit-millis", 250, 0, 60_000, "所有外掛在同一個 tick 裡的同步工作（BukkitScheduler）合計最多做幾毫秒。超過時，這個 tick 有 100 件以上的外掛開始落後：剩下的延後到之後的 tick，用剩餘的時間分批做，好幾個外掛落後時輪流，並在主控台記錄。不到 100 件的外掛照樣當場做完，所以只有幾件很久的工作時仍會超過。做的時候其他區域仍要停住。落後的外掛做完一個 tick 才前進，它的延遲工作也跟著晚，計時器在每個時間用滿的 tick 最多少輪到一次；自己的工作順序不變，一般工作的件數也不變；不同外掛之間的先後可能改變。每個 tick 新增的工作長期比這個時間多時追不上，延後的件數會一直增加，沒有上限，要調高這個數字或設成 0。停止伺服器時會先做完，最多 30 秒。0 代表不限制，和 Paper 一樣當場做完，工作太多時所有玩家都會停住。"),
            bool(yaml, "plugins.region-turns", true, "外掛的同步工作停住所有區域之後，先讓每個區域各走完一個 tick，再開始下一個全域 tick。讓出的時間不會比停住的久，最多 1 秒。平常停住的時間很短，不會多等。關閉時全域 tick 照自己的時間表開始，外掛很重時區域可能一直走不完一個 tick，玩家會一直停住。"),
            bool(yaml, "plugins.canvas-api", true, "提供 CanvasMC 的外掛 API，plugin.yml 或 paper-plugin.yml 寫了 canvas-supported: true 的外掛也算標示支援區域執行緒。排隊執行的外掛看不到這些類別。關閉時和 Folia 相同，標示不算數，所有外掛都找不到這些類別。"),
            blockStateSnapshots(yaml, canvas, announce)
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
            bool(yaml, "worlds.runtime-changes", true, "外掛可以在伺服器執行中建立與卸載世界。期間所有區域會停住。關閉時與 Folia 相同，外掛會收到 UnsupportedOperationException。"),
            auto.read("worlds.stop-to-create", "標示支援區域執行緒的外掛建立世界時，true 是停住所有區域，外掛接著可以直接使用新的世界。false 和 CanvasMC 相同，只有全域執行緒在做，其他區域照常執行，外掛要把工作交給新世界的區域。有外掛需要排隊執行時一律停住。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。")
        );
        this.memory = new Memory(
            bool(yaml, "memory.shared-advancements", true, "進度與配方的觸發條件由所有玩家共用，用到時才替玩家建立自己的進度。關閉時與 Folia 相同，每位玩家登入時各自建立一份。"),
            bool(yaml, "memory.compact-sections", true, "區塊裡只有少數幾種方塊的 section 不建立用不到的對照表，沒有內容的共用一份。關閉時與 Folia 相同。"),
            bool(yaml, "memory.lazy-random-tick-index", true, "section 裡第一次有會隨機更新的方塊時才建立索引。關閉時與 Folia 相同，載入時就建立。"),
            bool(yaml, "memory.skip-unread-ranges", true, "不登記伺服器沒有讀取的三種玩家範圍。只有直接讀取核心內部類別的外掛可能需要關閉；關閉時與 Folia 相同。"),
            bool(yaml, "memory.track-offline-players", true, "記錄離線後仍留在記憶體裡的玩家，用 /lightcone offline 查看，可以找出沒有釋放玩家的外掛。只記名稱與時間，不會延長玩家物件留在記憶體的時間。"),
            bool(yaml, "memory.lazy-containers", true, "區塊載入時，箱子、木桶與界伏盒的物品先壓縮保留，第一次有人用到才解析，存檔內容不變。關閉時與 Folia 相同，載入時就解析。"),
            bool(yaml, "memory.release-retired-tasks", true, "實體消失後，外掛先前排在它身上的工作不會再執行，通知外掛之後就放掉。關閉時與 Folia 相同，外掛還留著這個實體時，工作也一起留在記憶體裡。")
        );
        this.travel = new Travel(
            auto.read("travel.keep-open-screens", "玩家傳送到同一個世界的其他區域時，true 是開著的畫面、游標與合成格的物品都照原版保留；false 與 Folia 相同，傳送前一律關閉，不通知外掛與用戶端。auto 平常是 true；從 CanvasMC 換過來時照它的做法，傳送到還沒載入的遠處之前關閉，並通知外掛與用戶端。"),
            auto.read("travel.paper-respawn", "玩家死亡後重生、看完終界片尾回到主世界時和 Paper 相同：外掛給的飛行能力會重設，滲漿、織網等死亡時的效果會發生，沒有打開畫面就不會觸發關閉畫面的事件。關閉時與 Folia 相同，保留飛行能力、沒有這些效果，並多一次關閉事件。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。"),
            fromCanvas(yaml, "travel.loading-screen", "true 是玩家傳送到遠處或別的世界時，一離開原地就顯示載入畫面，到達後才消失。false 和 Paper、Folia 相同，等目的地準備好才換過去，傳到同一個世界的遠處時沒有載入畫面。傳到附近已經載入的地方時都不顯示。auto 是照 CanvasMC 的 display-world-load-screen-for-cross-region-transfers，沒有它的設定檔時是 false。",
                canvas, "display-world-load-screen-for-cross-region-transfers", true, false).announce("傳送時先顯示載入畫面", announce)
        );
        this.entities = new Entities(
            bool(yaml, "entities.section-boxes", true, "查詢範圍內的實體時，先用連續存放的碰撞範圍排除碰不到的。結果與關閉時相同。"),
            bool(yaml, "entities.sensor-sort", true, "生物感測附近的實體時，每個實體只算一次距離再排序。結果與關閉時相同。"),
            bool(yaml, "entities.target-search", true, "生物找攻擊目標時，只對可能改變結果的對象檢查視線。結果與關閉時相同，只有一種例外：生物因為附近的玩家離開、換世界，或自己被外掛移走而暫停活動時，會沿用先前的視線結果，直到它再次查看那個對象；這段時間中間的方塊改變了，結果可能不同。"),
            bool(yaml, "entities.brain-steps", true, "村民這類生物每個 tick 會嘗試幾十種行為，先用記憶的有無排除不可能開始的。結果與關閉時相同。"),
            bool(yaml, "entities.poi-search", true, "村民搜尋床、工作站與鐘時，用固定大小的表記錄找過的範圍。結果與關閉時相同。")
        );
        this.time = new Time(
            bool(yaml, "time.clocks-catch-up", true, "伺服器落後時，日夜時鐘和遊戲時間補上相同的刻數。關閉時與 Folia 相同，日夜會越來越慢；流浪商人這類以整個世界計時的生物也會跟著變慢。")
        );
        this.commands = new Commands(
            bool(yaml, "commands.teleport-keeps-rotation", true, "傳送指令沒有指定方向時，保留玩家原本的方向；傳送到另一個實體時使用對方的方向，和原版相同。關閉時與 Folia 相同，方向會歸零。"),
            bool(yaml, "commands.restart", true, "提供 /restart 指令，全部存檔後才執行 spigot.yml 的 restart-script，並用 messages.restart 踢出玩家。關閉時與 Folia 相同，沒有這個指令；外掛呼叫重新啟動時，可能來不及存檔就結束，遺失最近的進度，也可能卡住不結束。"),
            bool(yaml, "commands.block-and-proxied-senders", true, "所有外掛都可以用指令方塊或代理的身分執行指令。關閉時只有排隊執行的外掛可以，其他外掛和在 Folia 上一樣收到例外。"),
            auto.read("commands.command-blocks", "server.properties 的 enable-command-block 開啟時，指令方塊與指令方塊礦車會執行指令。關閉時與 Folia 相同，指令方塊沒有作用。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。"),
            auto.read("commands.functions", "資料包可以自己執行函式，包括啟動時、每個 tick、進度獎勵、附魔效果與排定的函式。關閉時與 Folia 相同，都不執行；管理員仍可以用 /function 執行。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。"),
            auto.read("commands.wait-for-targets", "從主控台給玩家物品這類指令，對象在別的區域時，true 是停住所有區域、當場做完，結果和 Paper 相同。false 和 CanvasMC 相同，give、effect、tp、setblock、time 這類指令交給對象所在的區域執行，前面加上 execute as、execute at 時也一樣；其他區域不會停下來，但指令結束時對方可能還沒收到。計分板、隊伍、data 這類指令一律停住所有區域。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。")
        );
        this.crashProtection = new CrashProtection(
            bool(yaml, "crash-protection.players-moved-while-tracked", true, "外掛在玩家開始看見某個實體的事件裡把玩家傳走時，伺服器照常執行。關閉時與 Folia 相同，整台伺服器可能因此停止。"),
            bool(yaml, "crash-protection.players-leaving-while-tracked", true, "外掛在同一個事件裡把玩家或實體傳到別的區域後，不再送出那個實體。關閉時與 Folia 相同，玩家畫面上會留下已經不在的實體；實體是裝著地圖的展示框時，整台伺服器會停止。"),
            bool(yaml, "crash-protection.misplaced-entities", true, "實體的座標因為錯誤而指到別的區域時，拉回它所在的區塊並留下紀錄。關閉時與 Folia 相同，這個實體下一次移動會讓整台伺服器停止。"),
            bool(yaml, "crash-protection.delay-teleports", true, "實體正要加入世界、正要換區塊，或玩家還在加入途中時，外掛的傳送延後一個 tick。關閉時與 Folia 相同，整台伺服器會停止。"),
            bool(yaml, "crash-protection.verify-arrivals", true, "玩家或實體傳送抵達時核對座標與載具，被改掉就改回來；玩家離開後，原本的區域才發生的錯誤只留下紀錄。關閉時與 Folia 相同，這些情況會讓整台伺服器停止，或把玩家踢下線。"),
            bool(yaml, "crash-protection.reject-foreign-moves", true, "外掛直接改變別的區域的實體，或正在傳送、重生、登入的玩家與實體的位置時，位置維持不變，並在主控台寫出是哪個外掛；Folia 會丟出例外的情況仍會丟出相同的例外。關閉時與 Folia 相同，座標會先被改掉，實體抵達時可能讓整台伺服器停止。"),
            bool(yaml, "crash-protection.finish-region-changes", true, "區域合併或分割時，有資料搬移失敗，或區域的登記對不起來時，記錄錯誤並把其他資料搬完。關閉時與 Folia 相同，新的區域會沒有登記，當下或之後附近的區塊載入時，整台伺服器會停止。"),
            bool(yaml, "crash-protection.keep-core-parts", true, "外掛把伺服器的排程器換成自己的時，核心仍使用原本的，外掛拿到的是它換上去的。關閉時核心也會用外掛換上去的，類別不同時整台伺服器會停止，而且可能來不及存檔。")
        );
        this.saving = new Saving(
            bool(yaml, "saving.autosave-shared-data", true, "依 bukkit.yml 的 ticks-per.autosave，定期儲存計分板、天氣、時間、突襲、龍戰這類整個世界共用的資料。關閉時與 Folia 相同，只定期儲存地圖，其他等到正常關機才存；伺服器當機會退回上次開機時的內容。"),
            bool(yaml, "saving.protect-shared-data", true, "共用資料的檔案讀不出來時，先備份再寫入新的內容；寫入失敗時下次再試。關閉時與 Folia 相同，讀不出來的檔案會直接被蓋掉，資料找不回來；某次寫入失敗後可能不再存檔。"),
            bool(yaml, "saving.protect-player-data", true, "玩家的資料檔讀不出來時拒絕登入，檔案保持原樣；進度與統計讀不出來時先備份。關閉時與 Folia 相同，會當成新玩家登入，離線時用空的背包蓋掉原本的資料。"),
            bool(yaml, "saving.load-without-lock", true, "第一次讀取共用資料時，外掛可以同時讀取別的資料。關閉時與 Folia 相同，這種外掛會遇到 Recursive update 例外，或讓伺服器卡住。"),
            bool(yaml, "saving.fast-shutdown", true, "停止伺服器時，等所有區域都停住，就用全部的核心壓縮區塊，並同時等待全部的檔案寫入硬碟。存檔內容不受影響。停用這項設定時與 Folia 相同，依 paper-global.yml 的執行緒數壓縮，檔案一次等一個，玩家很分散時會停很久。"),
            bool(yaml, "saving.players-first-on-shutdown", true, "停止伺服器時先存玩家再存區塊，和 Paper 相同。區塊還沒存完就被面板強制結束時，玩家的背包與位置已經存好。停用這項設定時與 Folia 相同，玩家最後才存。"),
            bool(yaml, "saving.save-all-by-region", true, "/save-all 由各區域在自己的 tick 存檔，其他區域照常執行，全部存完才回報。關閉時所有區域都停下來，由一條執行緒依序存完，載入的區塊越多停越久。外掛代為執行時一律停下來，當場存完。Folia 沒有這個指令。")
        );
        this.threads = new Threads(
            bool(yaml, "threads.use-more-cores", true, "paper-global.yml 的 threaded-regions.threads 是自動（-1）時，用四分之三的核心執行區域。關閉時照 Folia 的方式計算，16 個邏輯核心只開 2 條。"),
            bool(yaml, "threads.honor-catchup-ticks", true, "paper-global.yml 的 misc.catchup-ticks 有作用：有設定時，落後的區域會補跑 tick。關閉時與 Folia 相同，那個設定沒有作用，落後的時間一次算完。")
        );
        this.connections = new Connections(
            bool(yaml, "connections.honor-player-shuffle", true, "spigot.yml 的 settings.player-shuffle 有作用，依設定的間隔打亂處理玩家的順序。關閉時與 Folia 相同，每個 tick 都打亂。"),
            bool(yaml, "connections.joins-per-tick", true, "paper-global.yml 的 misc.max-joins-per-tick 是每個 tick 可以登入幾人，和 Paper 相同。關閉時與 Folia 相同，變成同時登入中的人數上限，停在資源包畫面的玩家會擋住其他人。"),
            bool(yaml, "connections.reset-position-on-join", true, "玩家剛進服時，從伺服器放他的位置開始檢查移動。關閉時與 Folia 相同，連線很快的玩家，第一步可能被判成移動太快而拉回原位，主控台會出現 moved too quickly。")
        );
        this.network = new Network(
            fromCanvas(yaml, "network.lenient-keepalive", "伺服器每秒向用戶端確認一次連線。true 是寬鬆的做法：回應的順序不對、重複或晚到都不斷線，連續 30 次（平常是 30 秒）都沒有有效的回應才斷線，適合網路不穩的玩家。false 和 Paper、Folia 相同，順序不對或認不得的回應會立刻斷線。auto 是照 CanvasMC 的 networking.purpur-alternative-keepalive，沒有它的設定檔時是 false。",
                canvas, "networking.purpur-alternative-keepalive", false, false).announce("寬鬆的連線確認", announce),
            fromCanvas(yaml, "network.filter-velocity", "true 是定期同步實體時，只有掉落物、終界之眼、魷魚、界伏蚌飛彈與終界龍還會單獨送出速度，流量比較少。其他實體的位置照常同步，擊退、火球與剛出現時的速度也照送。false 和 Paper、Folia 相同，每種實體的速度都送。auto 是照 CanvasMC 的 networking.filter-velocity-packet，沒有它的設定檔時是 false。",
                canvas, "networking.filter-velocity-packet", false, false).announce("只送用得到的速度封包", announce)
        );
        this.events = new Events(
            bool(yaml, "events.pre-login", true, "玩家登入時觸發舊的 PlayerPreLoginEvent。關閉時與 Folia 相同，不觸發；只用這個事件的封鎖名單或白名單外掛會失效，任何人都進得來。"),
            bool(yaml, "events.spawn-location", true, "玩家加入時觸發 PlayerSpawnLocationEvent，外掛可以決定出現的位置。關閉時與 Folia 相同，不觸發。"),
            bool(yaml, "events.conversations", true, "外掛可以在聊天欄向玩家提問並讀取回答（Conversation API）。關閉時與 Folia 相同，玩家回答時會出錯。"),
            bool(yaml, "events.sync-chat", true, "玩家聊天時觸發舊的 PlayerChatEvent 與 ChatEvent。關閉時與 Folia 相同，不觸發；只用這些事件的聊天過濾外掛沒有作用。"),
            auto.read("events.native-plugins", "標示支援區域執行緒的外掛，也收得到 Folia 不觸發的事件：傳送、換世界、重生、傳送門、進服位置、自動存檔、用 unloadWorldAsync 卸載世界，以及上面幾項舊事件。關閉時只有排隊執行的外掛收得到。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同，從來沒有執行過的處理函式才不會突然開始執行；這時 /save-all 與 World.save() 的 WorldSaveEvent 也只通知排隊執行的外掛。"),
            auto.read("events.check-unheard", "外掛在錯誤的執行緒觸發事件，而且沒有任何外掛監聽它時，true 是和 Paper、Folia 相同，丟出例外；false 和 CanvasMC 相同，當作沒有發生。有外掛監聽時一律丟出例外。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。")
        );
        this.managementServer = new ManagementServer(
            bool(yaml, "management-server.run-requests", true, "執行伺服器管理協定（server.properties 的 management-server-enabled）收到的請求。關閉時與 Folia 相同，幾乎所有請求都會失敗。")
        );
        final Set<String> autoWorldKeys = new HashSet<>();
        new WorldSettings(new WorldSettings.Source() {
            @Override
            public boolean read(final String key, final boolean fallback, final String comment) {
                return bool(yaml, WORLDS + ".default." + key, fallback, comment);
            }

            @Override
            public boolean readAuto(final String key, final String comment) {
                autoWorldKeys.add(key);
                return auto.read(WORLDS + ".default." + key, comment);
            }
        });
        yaml.setComments(WORLDS, List.of("可以分世界設定的項目。default 是所有世界的預設值；要讓某個世界不同時，加上世界名稱，只寫要改的項目，例如：", "  minecraft:the_nether:", "    locator-bar: false"));
        this.checkWorlds(autoWorldKeys);
        if (!auto.adopted.isEmpty()) {
            LOGGER.info("從 CanvasMC 換過來，這幾項照它的做法：{}。要改用 LightCone 在其他伺服器的預設做法，就在 config/lightcone.yml 寫 true", String.join("、", auto.adopted));
        }
        if (!auto.kept.isEmpty()) {
            LOGGER.info("從 CanvasMC 換過來，但 config/lightcone.yml 裡這幾項寫了 true，所以和原本不同：{}。要照 CanvasMC 的做法，就改成 auto", String.join("、", auto.kept));
        }
    }

    public static LightConeConfig get() {
        return instance;
    }

    /**
     * 每個世界建立時呼叫一次。
     *
     * @param names 這個世界可以用的名稱，前面的優先
     */
    public WorldSettings world(final String... names) {
        return new WorldSettings(new WorldSettings.Source() {
            private Object chosen(final String key) {
                for (final String name : names) {
                    final String path = WORLDS + "." + name + "." + key;
                    if (LightConeConfig.this.yaml.isSet(path)) {
                        return LightConeConfig.this.yaml.get(path);
                    }
                }
                return LightConeConfig.this.yaml.get(WORLDS + ".default." + key);
            }

            @Override
            public boolean read(final String key, final boolean fallback, final String comment) {
                return this.chosen(key) instanceof final Boolean chosen ? chosen : fallback; // 寫錯的項目在 checkWorlds 就停止啟動了
            }

            @Override
            public boolean readAuto(final String key, final String comment) {
                return this.read(key, !LightConeConfig.this.compat.likeCanvas(), comment);
            }
        });
    }

    /** 啟動時就指出寫錯的項目。世界可能之後才建立，所以不檢查名稱。 */
    private void checkWorlds(final Set<String> autoKeys) {
        final ConfigurationSection worlds = this.yaml.getConfigurationSection(WORLDS);
        final Set<String> known = this.yaml.getConfigurationSection(WORLDS + ".default").getKeys(false);
        for (final String path : worlds.getKeys(true)) {
            if (worlds.isConfigurationSection(path)) {
                continue;
            }
            // 世界名稱裡可能有句點
            final String key = path.substring(path.lastIndexOf('.') + 1);
            if (worlds.get(path) == null && !known.contains(key)) {
                continue; // 只寫了世界名稱，底下還沒有項目
            }
            if (!path.startsWith("default.") && known.contains(key)) {
                if (autoKeys.contains(key)) {
                    chosen(worlds.get(path), WORLDS + "." + path);
                } else {
                    bool(worlds.get(path), WORLDS + "." + path);
                }
            } else if (!known.contains(key)) {
                LOGGER.warn("config/lightcone.yml 的 {}.{} 不是可以分世界設定的項目，沒有作用", WORLDS, path);
            }
        }
    }

    /** 外掛沒有指定時，讀取方塊得到方塊實體的副本，不是本體。 */
    public static boolean blockStateSnapshots() {
        return blockStateSnapshots;
    }

    /** CanvasMC 的設定檔在同一個資料夾。 */
    public static void load(final Path file) {
        load(file, file.resolveSibling(CanvasSettings.FILE_NAME));
    }

    /** 讀取設定並把缺少的項目補上預設值。讀取失敗時停止啟動，不可以默默改用預設值。 */
    public static void load(final Path file, final Path canvasFile) {
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            if (Files.exists(file)) {
                yaml.loadFromString(Files.readString(file));
            }
        } catch (final IOException | InvalidConfigurationException ex) {
            throw new IllegalStateException("無法讀取 " + file + "，請修正後再啟動", ex);
        }
        final String before = yaml.saveToString();
        final LightConeConfig loaded = new LightConeConfig(yaml, canvasFile);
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
        blockStateSnapshots = loaded.plugins.blockStateSnapshots();
    }

    private static boolean blockStateSnapshots(final YamlConfiguration yaml, final CanvasSettings canvas, final boolean announce) {
        final Choice choice = fromCanvas(yaml, "plugins.block-state-snapshots", "外掛用 getState() 讀取箱子、告示牌、生怪磚這類方塊時，true 是給副本，和 Paper、Folia 相同，外掛改完要呼叫 update() 才會生效；false 是直接給世界裡的那一個，和 CanvasMC 的預設相同，改了立刻生效。auto 是照 CanvasMC 的 config/canvas-server.yml，沒有那個檔案時給副本。",
            canvas, "tile-entity-snapshot-creation", false, true);
        if (announce) {
            LOGGER.info("外掛讀取方塊資料時給{}（依據：{}）", choice.value() ? "副本" : "世界裡的方塊實體", choice.source());
        }
        return choice.value();
    }

    /** @param source 給使用者看的依據 */
    private record Choice(boolean value, String source) {

        private boolean announce(final String name, final boolean announce) {
            if (announce && this.value) {
                LOGGER.info("{}：開啟（依據：{}）", name, this.source);
            }
            return this.value;
        }
    }

    /**
     * 可以照 CanvasMC 設定的項目。寫進檔案的預設值是 auto，才分得出使用者有沒有自己選。
     *
     * @param canvasDefault CanvasMC 的檔案裡沒有這一項時，它使用的值
     * @param fallback 沒有 CanvasMC 的設定檔時使用的值，和 Paper 相同
     */
    private static Choice fromCanvas(final YamlConfiguration yaml, final String path, final String comment, final CanvasSettings canvas,
                                     final String canvasKey, final boolean canvasDefault, final boolean fallback) {
        final Choice chosen = chosen(yaml, path, comment);
        if (chosen != null) {
            return chosen;
        }
        final Boolean imported = canvas.bool(canvasKey, canvasDefault);
        return imported == null ? new Choice(fallback, "預設值，和 Paper 相同") : new Choice(imported, "CanvasMC 的 " + CanvasSettings.FILE_NAME);
    }

    /** CanvasMC 固定照 Folia 那樣做、沒有對應設定的項目。從它換過來的伺服器，外掛與玩家都已經照那個做法運作。 */
    private static final class CanvasDefaults {
        private final YamlConfiguration yaml;
        private final boolean likeCanvas;
        /** 沒有自己選，所以照 CanvasMC 的項目。 */
        private final List<String> adopted = new ArrayList<>();
        /** 檔案裡寫了 true，所以沒有照 CanvasMC 的項目。 */
        private final List<String> kept = new ArrayList<>();

        private CanvasDefaults(final YamlConfiguration yaml, final boolean likeCanvas) {
            this.yaml = yaml;
            this.likeCanvas = likeCanvas;
        }

        private boolean read(final String path, final String comment) {
            return this.read(path, true, comment);
        }

        /** @param same 照 CanvasMC 的做法時，結果是不是真的和它相同；不是的話仍使用平常的值 */
        private boolean read(final String path, final boolean same, final String comment) {
            final Choice chosen = chosen(this.yaml, path, comment);
            if (chosen != null) {
                if (this.likeCanvas && chosen.value()) {
                    this.kept.add(path);
                }
                return chosen.value();
            }
            final boolean adopts = this.likeCanvas && same;
            if (adopts) {
                this.adopted.add(path);
            }
            return !adopts;
        }
    }

    /** @return 使用者自己選的值；寫 auto 時是 {@code null} */
    private static Choice chosen(final YamlConfiguration yaml, final String path, final String comment) {
        return chosen(value(yaml, path, "auto", comment), path);
    }

    private static Choice chosen(final Object value, final String path) {
        if (value instanceof final Boolean chosen) {
            return new Choice(chosen, "config/lightcone.yml 的 " + path);
        }
        if (!"auto".equals(value)) {
            throw invalid(path, value, " auto、true 或 false");
        }
        return null;
    }

    /** @return 沒有自己選時是 {@code null}，由用到的地方決定 */
    private static @Nullable Boolean optional(final YamlConfiguration yaml, final String path, final String comment) {
        final Choice chosen = chosen(yaml, path, comment);
        return chosen == null ? null : chosen.value();
    }

    private static boolean bool(final YamlConfiguration yaml, final String path, final boolean fallback, final String comment) {
        return bool(value(yaml, path, fallback, comment), path);
    }

    private static boolean bool(final Object value, final String path) {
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
