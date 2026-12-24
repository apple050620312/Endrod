# LightCone

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

多核心 Minecraft 伺服器平台。目標是讓單一伺服器的負載分散到所有 CPU 核心，並縮小高負載區域對其他玩家的影響。

以 [Folia](https://github.com/PaperMC/Folia) 26.3 為基底，修改以 patch 形式保存。

> **想法來自誰**：大部分核心想法，包括名稱裡的「光錐」，都來自 Endrod 的作者**廢土貓大（LogoCat）**。這裡是依公開影片與貼文獨立重做的非官方版本，詳見[來源與致謝](#來源與致謝)。目前和 Endrod 差在哪裡，見[對照表](docs/comparison.zh-TW.md)。

LightCone 還在開發階段，**不要用在正式環境，也不要拿重要的存檔來測試**。

## 目前可以做到

- 建置、啟動、連線與正常關閉。
- `/lightcone` 顯示全伺服器 TPS 與每位玩家實際得到的 TPS。`/lightcone plugins` 顯示每個排隊的外掛執行多久、讓別人等多久。輸出目前只有中文。
- 預設用四分之三的處理器執行區域。
- 區域比 Folia 小：只有完整載入的區塊才影響區域大小。視距 7 時，兩名玩家相距超過約 25 個區塊就能各自執行，關閉這項功能時約要 91 個。
- 進度、配方與區塊資料占用的記憶體比 Folia 少。200 名玩家在線的測試中，完整回收之後仍在使用的記憶體從 498 MB 降到 313 MB。箱子、木桶與界伏盒的物品等到有人用到才解析，6,144 個裝滿附魔裝備、書與界伏盒的容器從 630 MB 降到 125 MB。`/lightcone offline` 會列出離線後仍留在記憶體裡的玩家。
- 同一個區域內，平行找出哪些玩家看得到哪些實體。事件順序與送出的封包不變。
- 生物又多又擠時，省掉重複的感測、索敵與搜尋，並用閒置的執行緒先算好部分路徑。在平坦世界、只有一位玩家的測試中，2,000 隻生物時每個 tick 的時間約少三成。生物的行為不變，只有[一個例外](docs/design.zh-TW.md#62-大量生物)。
- 投射物、落下的方塊等移動很快的實體可以跨過區域邊界。Folia 會讓它們停在邊界。
- 區域合併與分割不會打亂機關的執行順序與計時，[190 項原版機制測試](compat/mechanics/README.zh-TW.md)全部通過。
- Folia 停用的片尾、獎勵箱與「沒有玩家時暫停」可以使用。流浪商人、巡邏隊與夜魅改由整個世界一起計算，不會因為玩家分散而生成更多。
- 記分板、天氣、襲擊等全世界共用的資料，依自動存檔的週期儲存。
- Folia 不觸發的重生、換世界、傳送、傳送門事件，以及同步的登入、出生點與聊天事件都會觸發，外掛可以取消或修改。
- 外掛可以在執行中加入進度，線上玩家的進度不會倒退。
- 一位玩家存檔或離線失敗時只記錄錯誤，伺服器繼續執行。
- 沒有標示支援區域執行緒的 Paper 外掛也能載入。這些外掛輪流執行，同一時間只有一個外掛的程式碼在跑；要讀寫其他區域時，其他區域會先停下來。
- Folia 停用的原版指令、指令方塊與資料包函式可以使用，例如 `scoreboard`、`team`、`data`、`function`、`schedule`。隊友傷害、碰撞與發光顏色照隊伍設定生效。
- 外掛可以使用記分板 API，定位列會顯示其他區域的玩家。
- 外掛可以在伺服器執行中建立、載入與卸載世界，例如多世界、空島與小遊戲外掛。標示支援區域執行緒的外掛要先加進 `plugins.queued` 才能使用。
- 舊版客戶端可以透過 ViaVersion、ViaBackwards 與 ViaRewind 連線。用協定轉換程式模擬 1.8、1.12.2、1.16.5、1.20.1 與 1.21.4 的客戶端，登入、挖掘與放置方塊、使用箱子、打鬥、傳送與死亡重生的結果都和 Paper 相同；還沒有用真正的舊版遊戲測過。
- 地形、實體、世界共用資料或玩家資料讀取失敗時，不會用空白內容蓋掉硬碟上的檔案。檔案損壞到必須改寫時，會先備份整個檔案。玩家資料讀不出來時會拒絕登入，不會讓他以新玩家的身分進來。

設定檔是 `config/lightcone.yml`，所有項目見[設定說明](docs/configuration.zh-TW.md)。大部分項目用來關閉一項和 Folia 不同的行為，其中和遊戲玩法有關的可以分世界設定。

`regions.compact`、`parallel.entity-tracker` 與 `handoff.enabled` 可以分別關閉區域縮小、平行追蹤與跨區移動。`regions.buffer-sections` 調整區域之間的緩衝，`entities` 底下的五項與 `parallel.pathfinding` 可以關閉生物運算的改動，`memory` 底下的六項可以逐一關閉省記憶體的做法。`plugins.allow-unsupported` 關閉後，只載入標示支援的外掛；`plugins.queued` 可以強制指定的外掛排隊。`worlds.runtime-changes` 關閉後，和 Folia 一樣不能在執行中建立或卸載世界。

## 目前的限制

- 拿 502 個公開外掛和 Paper 26.3 逐行比對過一組基本動作：登入、下指令、挖掘與放置方塊、使用箱子與漏斗、打鬥、傳送、進入地獄和死亡重生。測試環境的 Paper 能啟用其中 481 個：437 個結果和 Paper 相同，44 個有差異。有差異的都逐一看過：39 個是隨機結果、訊息早晚這類和相容性無關的原因，4 個會踢掉沒有登入或沒有裝模組的假玩家，所以沒有測到，1 個當時確認有問題，現在已經修好（Level = Border 沒辦法讓別的區域的玩家受傷）。外掛大部分的功能還沒有測過。
- 另外挑了 14 個會大幅影響玩法的外掛，由四名假玩家分散在四個區域照實際玩法操作：圈地與授權（GriefPrevention、ClaimChunk）、拍賣買賣（auction-house-plugin、AuctionHousePlus）、一格空島（AOneBlock）、決鬥（Duels-Optimised）、自訂方塊與物品（CraftEngine）、任務（Quests）、寵物（SimplePets）、RPG 與怪物（EliteMobs、ValhallaMMO、AuraSkills、CustomDrops、StackMob）。和 Paper 的差異只有隨機結果、先後順序，以及決鬥外掛走自己的 Folia 流程時多出的一行訊息。這 14 個以外，已知還有一個問題：MythicMobs 對全世界玩家施放的部分技能只對同一區的玩家有效；在 `plugins.queued` 加入 `MythicMobs` 後，結果和 Paper 相同。
- 另外替 174 個會影響玩法的外掛自動執行指令、點選單，和 Paper 各跑兩場。每個外掛有次數上限，所以不是每個指令和選單都測到。168 個有完整結果，其中 145 個真的走到指令或選單。168 個裡有 115 個和 Paper 完全相同，整批沒有停機、物品遺失或複製。其餘 53 個都逐一查過：32 個是時間點、隨機或先後順序造成的，8 個重跑後和 Paper 相同，11 個是設計上的差異，例如 WorldEdit 會認出這是 Folia 系列的伺服器，所以不提供 `//regen`；`max-tnt-per-tick` 和 Folia 一樣由每個區域各自計算，Paper 則是整個世界共用。剩下 2 個是我們的問題，還在修：PvPManager 停服時可能沒有存玩家資料，IridiumSkyblock 建立空島比 Paper 慢。
- 排隊的外掛越忙，其他區域等待的時間越長，多核心的好處就越少，見[設計第 8.6 節](docs/design.zh-TW.md#86-成本)。
- 外掛又多又重時，目前比 Paper 卡。48 名假玩家搭配一組很吃效能的外掛（包括 LevelledMobs、EliteMobs、BetonQuest 等）時，玩家所在區域平均只有 1.4～2.1 TPS，同一台主機的 Paper 是 7.4～13.3 TPS（三台主機各測一場）。還有一個正在修的問題：43 個重度外掛加 48 名假玩家時，LevelledMobs 排進的同步工作堆積後一次做完，有一場整台停住約 37 秒，7 名玩家斷線。同一組外掛在 Paper 上跑得夠久也會停住，量到最長的一次超過 25 秒，沒有玩家斷線。原因見[設計第 8.6 節](docs/design.zh-TW.md#86-成本)。
- 功能測試已經在 Linux 上執行，但還沒有連續數天的測試，也還沒有正式的效能數字。
- 其他和 Paper 不同的地方，見[設計第 11 節](docs/design.zh-TW.md#11-和-paper-不同的地方)。

## 目標

- 依區域平行運算，充分使用多核心。
- 縮小玩家活動的影響範圍，避免高負載區域拖慢鄰近玩家。
- 沒有標示支援區域執行緒的 Paper 外掛也能執行。
- 每一項改動都能用設定單獨關閉，做法和 Paper 一樣；預設值是行為和原版相同、最佳化開到最滿的組合。
- 用可重現的 benchmark 衡量每項改動。

設計內容見 [docs/design.zh-TW.md](docs/design.zh-TW.md)，開發順序見 [docs/plan.zh-TW.md](docs/plan.zh-TW.md)。

和 Paper 是否相同，用實際執行的結果比對：[原版機制](compat/mechanics/README.zh-TW.md)、[外掛 API](compat/plugin-api/README.zh-TW.md)。

## 衡量指標

| 指標 | 定義 |
| --- | --- |
| 玩家 TPS | 每位玩家所在區域的 TPS 加總，除以玩家數 |
| 最差區域 TPS | 所有區域中最低的 TPS |
| 卡頓玩家比例 | 所在區域 TPS 低於 15 的玩家比例 |

## 建置

需要 Git 與 JDK 21 以上；編譯用的 JDK 25 會自動下載。建置時會用 Git 套用 patch，所以要先在 Git 設定名稱與信箱（`git config --global user.name` 與 `git config --global user.email`）。

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

執行檔會放在 `lightcone-server/build/libs/`。Windows 要先執行 `git config --global core.longpaths true`。

外掛看到的版本是 `26.3.build.<編號>-alpha`，編號用環境變數 `BUILD_NUMBER` 指定，沒有指定時是 0。

第一次啟動伺服器前，需要自行閱讀並同意 [Minecraft EULA](https://aka.ms/MinecraftEULA)。

## 資料夾

| 路徑 | 內容 |
| --- | --- |
| `lightcone-server/` | 伺服器程式與 patch |
| `lightcone-api/` | API 與 patch |
| `benchmark/` | 量測工具與情境 |
| `compat/` | 和 Paper 比對行為的測試 |
| `tools/` | 開發用的工具 |
| `docs/` | 設計、設定說明、開發計畫與來源 |

## 來源與致謝

**想法：廢土貓大（LogoCat）。** 貓大為台灣的 Minecraft 伺服器「廢土」打造了 Endrod。以下想法都來自貓大公開的[影片](https://www.youtube.com/@LogoCat)與貼文：

- 在 Folia 上加一層，讓沒改過的 Paper 外掛也能執行。
- 「時空光錐」：盡量縮小每位玩家影響的範圍，讓區域早點分開。
- 把單一區域內的工作分給多顆核心，最後依序彙整結果。
- 以玩家實際感受為準的 TPS 指標。

我們的做法不一定和貓大相同，測試後改掉的地方也寫在來源說明裡。就我們所知，Endrod 的程式碼沒有公開。這個 repository 沒有使用它的程式碼，和廢土貓大、廢土伺服器沒有合作關係，對方也沒有替這個專案背書。這裡的錯誤由我們負責。

我們也問過貓大。貓大說，直接拿影片當提示詞交給 AI，「當然可以」做得出來，也提醒了責任、需求和外掛平行的難處，見[貓大的回覆](docs/credits.zh-TW.md#貓大的回覆)。

**程式碼：** 建立在 Folia、Paper 與它們的上游專案之上。

每個想法的出處、影片與貼文連結，以及參考的論文和專案，見 [docs/credits.zh-TW.md](docs/credits.zh-TW.md)。

## 授權

伺服器程式沿用 Folia 的 [GPL-3.0](LICENSE)。Paper 與 Folia 各檔案保留原本的著作權聲明。

這不是 Minecraft 官方產品，沒有經過 Mojang 或 Microsoft 認可，也和它們沒有關係。
