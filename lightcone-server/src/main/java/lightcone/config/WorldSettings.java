package lightcone.config;

/**
 * 可以分世界設定的項目，對應 {@code world-settings}。每個世界建立時讀一次，存在世界物件裡。
 *
 * <p>關閉後的行為都和 Folia 相同。
 */
public final class WorldSettings {

    /** 讀取一個項目。 */
    interface Source {
        boolean read(String key, boolean fallback, String comment);

        /** 從 CanvasMC 換過來時照它的做法，其他伺服器是 {@code true}。檔案裡寫 auto。 */
        default boolean readAuto(final String key, final String comment) {
            return this.read(key, true, comment);
        }
    }

    /** 流浪商人、巡邏隊、夜魅、貓、圍村以整個世界計時 */
    public final boolean specialMobsPerWorld;
    /** 登出時終界珍珠跟著主人 */
    public final boolean pearlsFollowOwner;
    /** 終界片尾 */
    public final boolean endCredits;
    /** 沒有地獄門可用時留在原地 */
    public final boolean stayWithoutPortal;
    /** {@code --bonusChest} */
    public final boolean bonusChest;
    /** 重生時扣重生錨的電量 */
    public final boolean anchorCharge;
    /** 重生點的搜尋順序與世界 */
    public final boolean vanillaRespawnSearch;
    public final boolean locatorBar;
    /** 第一次使用的折躍門找到出口後，送走等在門裡的對象 */
    public final boolean gatewayFirstUse;
    /** 折躍門找出口時，終界珍珠停在門裡 */
    public final boolean gatewayHoldsPearls;
    /** 終界珍珠命中的當下就傳送 */
    public final boolean instantPearls;
    /** 寵物當下就傳送到主人身邊 */
    public final boolean instantPets;
    /** 生怪上限以整個世界計算 */
    public final boolean mobCapWholeWorld;
    /** 消失距離看整個世界的玩家 */
    public final boolean despawnWholeWorld;
    /** 生怪磚看得到其他區域的玩家 */
    public final boolean spawnersSeeAllPlayers;
    /** 區域邊緣的方塊更新交給隔壁 */
    public final boolean borderUpdates;
    /** 主人與擊殺者在別的區域時照算 */
    public final boolean remoteCredit;
    /** 龍死在別的區域時由祭壇所在的區域收尾 */
    public final boolean remoteDragonFight;
    /** 拴繩主人在別的區域時當場斷開 */
    public final boolean remoteLeash;
    /** 蜜蜂記得太遠的花與蜂巢 */
    public final boolean beesRemember;
    /** 旁觀的鏡頭跟著對象傳送 */
    public final boolean cameraFollows;
    /** 區域合併時保留方塊排程的優先權 */
    public final boolean keepTickPriority;
    /** 區域合併時平移方塊排程的存檔時刻 */
    public final boolean keepTickSaveTime;
    /** 區域分合時保留掛機玩家的生怪範圍 */
    public final boolean keepSpawnRange;

    WorldSettings(final Source source) {
        this.specialMobsPerWorld = source.readAuto("special-mobs-per-world", "流浪商人、掠奪者巡邏隊、夜魅、貓與殭屍圍村以整個世界計時，和原版相同。關閉時每個區域各自計時，玩家越分散，出現得越頻繁，流浪商人的機率也不會存檔。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。");
        this.pearlsFollowOwner = source.read("ender-pearls-follow-owner", true, "玩家登出時，還在飛的終界珍珠跟著他存檔，下次登入再繼續飛，和原版相同。關閉時珍珠留在世界裡。");
        this.endCredits = source.read("end-credits", true, "玩家第一次從終界的出口離開時播放片尾，和原版相同。關閉時直接回到重生點。片尾只在原版的終界播放，所以只有 minecraft:the_end 的值有作用。");
        this.stayWithoutPortal = source.read("stay-when-no-nether-portal", true, "另一邊沒有地獄門，也找不到地方建新的門時，留在原地；旁觀者只能使用已經有的門。和原版相同。關閉時會直接送到目的地的座標，可能卡在方塊裡；旁觀者也會建出新的門。");
        this.bonusChest = source.read("bonus-chest", true, "使用 --bonusChest 建立世界時放置獎勵箱。關閉時這個參數沒有作用。");
        this.anchorCharge = source.read("respawn-anchor-uses-charge", true, "在重生錨重生時用掉一格電量，和原版相同。關閉時電量不會減少，重生錨可以無限使用。");
        this.vanillaRespawnSearch = source.readAuto("vanilla-respawn-search", "沒有床或重生錨時，依原版的順序尋找安全的重生位置，並使用指令設定的重生世界。關閉時在範圍內隨機選擇位置，一律重生在主世界。要不要使用重生世界，看的是主世界的這個設定。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。");
        this.locatorBar = source.read("locator-bar", true, "顯示定位列。關閉時不論遊戲規則怎麼設定，都看不到任何人。");
        this.gatewayFirstUse = source.read("end-gateway-first-use", true, "第一次使用的終界折躍門找到出口後，馬上送走等在門裡的玩家與實體，並記住出口。關閉時第一次只尋找出口，要離開再碰一次才會傳送；落點也會高半格。");
        this.gatewayHoldsPearls = source.read("end-gateway-holds-pearls", true, "折躍門第一次尋找出口時，丟進去的終界珍珠停在門裡等待。關閉時珍珠會直接飛走。需要同時開啟 end-gateway-first-use。");
        this.instantPearls = source.read("instant-ender-pearls", true, "終界珍珠命中的當下就傳送玩家，和平難度不生成終界蟎，和原版相同。關閉時一律晚一個遊戲刻才傳送。");
        this.instantPets = source.read("instant-pet-teleports", true, "寵物追上主人時當下就傳送，和原版相同。關閉時一律晚一個遊戲刻。");
        this.mobCapWholeWorld = source.readAuto("mob-cap-whole-world", "Paper 的 per-player-mob-spawns 關閉時，生怪上限以整個世界計算，和原版相同。關閉時每個區域各有一份上限，怪物總數會隨區域數量增加。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。");
        this.despawnWholeWorld = source.readAuto("mob-despawn-whole-world", "怪物要不要消失，看的是整個世界最近的玩家，和原版相同。關閉時，附近沒有玩家的區域裡，怪物永遠不會消失。auto 平常是 true；從 CanvasMC 換過來時是 false，和原本相同。");
        this.spawnersSeeAllPlayers = source.read("spawners-see-all-players", true, "啟動範圍超過 32 格的生怪磚看得到其他區域的玩家。關閉時只看得到同一個區域的玩家。");
        this.borderUpdates = source.read("redstone-across-regions", true, "紅石、鐵軌、絆線與其他方塊更新走到區域邊緣或還沒載入的位置時，交給隔壁處理，不會遺失。關閉時直接丟棄，紅石機器可能卡住。");
        this.remoteCredit = source.read("credit-players-in-other-regions", true, "三叉戟或箭的主人已經走到別的區域時，三叉戟照樣飛回主人手上，擊殺數、分數與進度也照算。關閉時三叉戟不會回來，別人撿得走，擊殺不計。");
        this.remoteDragonFight = source.read("dragon-fight-across-regions", true, "終界龍死在離祭壇很遠的地方時，出口與折躍門由祭壇所在的區域產生。關閉時會出現例外，伺服器可能停止；regions.compact 開啟時更容易發生。");
        this.remoteLeash = source.read("leash-across-regions", true, "牽著動物的玩家已經在別的區域時，拴繩當下斷開並掉落，和原版距離太遠時相同。關閉時會多等 5 秒。");
        this.beesRemember = source.read("bees-remember-flowers", true, "蜜蜂離花或蜂巢太遠時只是暫時不去，被帶回來後還記得位置，和原版相同。關閉時會直接忘記。");
        this.cameraFollows = source.read("spectator-camera-follows", true, "旁觀的對象傳送到很遠的地方時，鏡頭留在他身上並跟過去。關閉時會先切回自己，再跳到新的位置。");
        this.keepTickPriority = source.read("keep-block-tick-priority", true, "兩個區域合併時，保留中繼器與比較器等方塊的執行順序。關閉時順序會改變，紅石機器的結果可能不同。");
        this.keepTickSaveTime = source.read("keep-block-tick-save-time", true, "兩個區域合併時，一併調整方塊排程的存檔時間。關閉時，自動存檔可能漏掉剛合併的區塊裡還沒執行的方塊排程。");
        this.keepSpawnRange = source.read("keep-idle-player-spawn-range", true, "區域合併或分開後，沒有移動的玩家周圍仍然計入生怪範圍。關閉時，掛機玩家周圍生成的怪物會變少，直到他移動為止。");
    }
}
