# 外掛相容性

[<kbd>English</kbd>](compatibility.md) <kbd><b>繁體中文</b></kbd>

沒有標示支援區域執行緒的 Paper 外掛不用修改就能載入。這些外掛輪流執行，同一時間只有一個外掛的程式碼在跑，做法見[設計第 8 節](design.zh-TW.md#8-外掛相容層)。

是否相容，是把同一個外掛放到 LightCone 與 Paper 26.3 上各跑一次，再比對結果。下面的數字只代表測過的動作，外掛大部分的功能還沒有測過。

## 六類外掛

目標是下面六類都能用。

| 種類 | 目前 | 怎麼執行 |
| --- | --- | --- |
| Bukkit 外掛 | 可以用 | 輪流執行 |
| Paper 外掛 | 可以用 | 輪流執行 |
| 也支援 Folia 的外掛 | 可以用 | 直接在各個區域執行，少數[預設排隊](#自動改成排隊的外掛) |
| 專門寫給 Folia 的外掛 | Folia 的 API 都在，但還沒有專門測過 | 直接在各個區域執行 |
| 也支援 CanvasMC 的外掛 | 可以用 | 直接在各個區域執行 |
| 專門寫給 CanvasMC 的外掛 | 可以用，[實際操作過 5 個](#canvasmc-的外掛-api) | 直接在各個區域執行 |

下面的測試是和 Paper 比對。測過的公開外掛裡，約三分之一標示支援 Folia。

## CanvasMC 的外掛 API

`plugins.canvas-api` 打開時（預設），LightCone 提供 CanvasMC 自己的外掛 API，標示 `canvas-supported: true` 的外掛直接在各個區域執行。提供的內容：

- 傳送、傳送門、重生、終界片尾、玩家存檔與卸載世界的事件，可以取消或修改的項目和 CanvasMC 相同。
- 查詢與調整單一區域的 tick 速率，暫停或衝刺一個區域，以及讓外掛在每個區域存放自己的資料。
- 不必先停住自己就能卸載世界、在關閉伺服器時照位置安排收尾、查詢離線玩家的重生點。

`simd` 裡加速地圖顏色轉換的類別沒有提供。它們需要另外加啟動參數，我們也沒有找到公開外掛使用。

我們把 5 個公開外掛放到 CanvasMC 26.3-1063 與 LightCone 上，做同樣的操作再比對：

| 外掛 | 操作 | 結果 |
| --- | --- | --- |
| Skyllia（搭配 WorldEdit） | 建島、設定並傳送到首頁與傳送點、在島上死亡重生、改生態域、去地獄的島、刪島後再建一座 | 相同 |
| TelentityX | 騎馬、頂著或牽著動物、帶著狼時，傳送到遠處與另一個世界 | 相同 |
| TownyFlight（搭配 Towny） | 在自己的城鎮飛行，離開城鎮、換世界、死亡重生、刪除城鎮 | 相同 |
| PetalAntiFreecam（搭配 packetevents） | 在隱藏方塊的高度上下、遠處與另一個世界之間傳送，重新載入設定 | 相同 |
| CanvasRespawnFix（搭配 EssentialsX） | 死亡後重生到 EssentialsX 設定的重生點 | LightCone 可以用；CanvasMC 不載入 EssentialsX，無法比較 |

和 CanvasMC 不同、外掛可能會遇到的地方：

- 只懂 Paper 的外掛也會收到同一次傳送、傳送門或重生的 Paper 事件。同時監聽兩種事件的外掛只收到 CanvasMC 的，不會通知兩次。
- 事件處理函式裡可以再傳送同一個對象，CanvasMC 會丟出例外。
- 重生後的事件給實際重生的位置，抵達後的事件給傳送前的朝向。CanvasMC 給的是修改前的位置與傳送後的朝向。
- 用重生錨重生時，如果外掛改了重生位置，會退回重生錨的電量。
- 卸載世界時所有區域會短暫停住。不要在區域執行緒裡等全域執行緒建立或卸載世界，兩邊會互相等待。LightCone 通常在一秒左右放棄並說明原因；如果同時有輪流執行的外掛一直存取別的區域，就會等到外掛自己設的時限，這段期間其他區域也停住。
- 區域的 tick 速率最低是 1，CanvasMC 可以到 0.01。

## 從 CanvasMC 換過來

換掉 jar 就能繼續用原本的資料夾，不必轉換世界與玩家資料。CanvasMC 的設定檔只會讀取，不會改寫。換之前先停止伺服器並備份。

- 標示支援區域執行緒的外掛，在 CanvasMC 上收不到 Paper 的傳送、換世界、重生與傳送門事件，指令方塊與資料包函式也沒有作用。換過來之後預設照舊，外掛裡從來沒有執行過的部分才不會突然開始執行。
- 死亡後一律在主世界重生並保留飛行能力，傳送到遠處時關閉開著的畫面，傳送之前也先關掉別人正在看的物品欄，都和原本相同。
- 區域的大小和 CanvasMC 相同（`regions.compact`）。標示支援區域執行緒的外掛直接讀寫別的區域時，也和原本一樣丟出例外（`plugins.borrow-regions`）。
- 主控台或外掛代發的指令，例如給玩家物品、傳送玩家、修改計分板，不會停住其他區域（`commands.wait-for-targets`）。標示支援區域執行緒的外掛呼叫 `BukkitScheduler` 時丟出例外（`plugins.legacy-scheduler`）；在錯誤的執行緒觸發沒有外掛監聽的事件時，當作沒有發生（`events.check-unheard`）。這些也和原本相同。
- 外掛在執行中建立世界時，其他區域照常執行，和原本相同（`worlds.stop-to-create`）。裝了需要排隊執行的外掛之後，建立世界期間會停住所有區域。
- 流浪商人這類特殊生物出現的頻率、生怪上限與怪物消失的範圍，和原本一樣以每個區域計算（`world-settings` 的 `special-mobs-per-world`、`mob-cap-whole-world`、`mob-despawn-whole-world`）。
- 以上這些在[設定說明](configuration.zh-TW.md)裡是 `auto`，啟動時主控台會列出來。想改用原版或 Paper 的做法，就把那一項寫成 `true`。用較早的 LightCone 開過的資料夾，設定檔裡已經寫了 `true`，會當成自己選的，啟動時也會列出來；要和 CanvasMC 相同，請改成 `auto`。
- 確認外掛都正常之後，可以把 `regions.compact` 寫成 `true`，換成 LightCone 比較小的區域，散開的玩家更容易分到不同的核心。在 CanvasMC 屬於同一個區域的兩處可能因此分開；外掛直接讀寫另一邊時，會暫時停住其他區域讓它做完，經常這樣做的外掛很多時會變慢。
- 外掛用 `getState()` 讀取箱子、告示牌這類方塊時，CanvasMC 預設直接給世界裡的那一個，Paper 給的是副本。資料夾裡有 `config/canvas-server.yml` 時，LightCone 照它的設定。
- 還在飛的終界珍珠，CanvasMC 另外存成一個檔案。LightCone 會讀進來，之後和原版一樣存在玩家的存檔。CanvasMC 也會讀玩家的存檔，所以換回去也不會掉。
- `paper-global.yml` 的 `threaded-regions.scheduler: AFFINITY` 可以留著。LightCone 沒有這個排程器，會改用自己的，並在主控台說明。玩家的操作與區域的工作照樣在兩個 tick 之間就處理，不必等到下一個 tick（`regions.tasks-between-ticks`）。
- 寬鬆的連線確認（`networking.purpur-alternative-keepalive`）、減少速度封包（`networking.filter-velocity-packet`）與傳送時的載入畫面（`display-world-load-screen-for-cross-region-transfers`）照 CanvasMC 的設定。
- 用 CanvasMC 的指令替各個世界設定的視距與模擬距離會照著用。`spigot.yml` 有寫數字的世界照 `spigot.yml`；CanvasMC 不看那個檔案，兩邊不同時會在主控台說明。
- 木桶或終界箱設成超過 3 列時，LightCone 會停止啟動，不會動到任何檔案，因為多出來的物品會消失。請先在 CanvasMC 拿出那些物品、改回 3 列再換。
- 其他沒有對應的選項，改過的會在啟動時逐項列在主控台。

想保留換回去的選擇，要注意 CanvasMC 在每個世界多存了一個欄位，少了它就會重設那個世界的出生點與難度：

- `config/canvas-server.yml` 要留著。LightCone 看到這個檔案，才會替新建的世界補上這個欄位。
- 沒有 `compat.canvas-data` 這個設定的舊版 LightCone 會弄丟這個欄位。用舊版開過的世界，換回去之前要先用新版載入，再正常關閉伺服器一次。

## 502 個公開外掛的基本動作

逐行比對的動作有登入、下指令、挖掘與放置方塊、使用箱子與漏斗、打鬥、傳送、進入地獄和死亡重生。

| 結果 | 外掛數 |
| --- | ---: |
| 和 Paper 完全相同 | 431 |
| 有差異，但和相容性無關，例如隨機結果、訊息早晚、顯示的時間 | 42 |
| 會踢掉沒有登入或沒有裝模組的假玩家，所以沒有測到 | 5 |
| 確認是我們的問題，已經修好 | 1 |
| 沒有比對到結果 | 2 |
| 測試環境的 Paper 沒有啟用 | 21 |

- 修好的那一個是 Level = Border，原本沒辦法讓別的區域的玩家受傷。
- 沒有比對到結果的兩個，一個沒有跑完，另一個（VzBackpack）看不懂測試環境的版本字串，用正式的 jar 可以啟用。

## 174 個會影響玩法的外掛

自動執行指令、點選單，LightCone 與 Paper 各跑兩場。每個外掛有次數上限，所以不是每個指令和選單都測到。

- 168 個有完整結果，其中 145 個真的走到指令或選單。
- 整批沒有停機、物品遺失或複製。
- 168 個裡有 115 個和 Paper 完全相同。其餘 53 個都逐一查過：32 個是時間點、隨機或先後順序造成的，8 個重跑後和 Paper 相同，11 個是設計上的差異，2 個是我們的問題，已經修好：PvPManager 關閉伺服器時可能沒有存玩家資料，IridiumSkyblock 建立空島比 Paper 慢很多。

設計上的差異例如：`max-tnt-per-tick` 和 Folia 一樣由每個區域各自計算，Paper 則是整個世界共用。其中 WorldEdit、Towny、SellGUI 的差異來自它們認出這是 Folia 系列的伺服器，現在[預設排隊](#自動改成排隊的外掛)，已經和 Paper 相同。

## 14 個大型玩法外掛

由四名假玩家分散在四個區域，照實際玩法操作：

| 玩法 | 外掛 |
| --- | --- |
| 圈地與授權 | GriefPrevention、ClaimChunk |
| 拍賣買賣 | auction-house-plugin、AuctionHousePlus |
| 一格空島 | AOneBlock |
| 決鬥 | Duels-Optimised |
| 自訂方塊與物品 | CraftEngine |
| 任務 | Quests |
| 寵物 | SimplePets |
| RPG 與怪物 | EliteMobs、ValhallaMMO、AuraSkills、CustomDrops、StackMob |

和 Paper 的差異只有隨機結果、先後順序，以及決鬥外掛走自己的 Folia 流程時多出的一行訊息。

## 不重開伺服器就載入、卸載外掛

用 PlugManX 3.2.1 測過，`list`、`info`、`lookup`、`usage`、`deps`、`load`、`unload`、`reload`、`enable`、`disable`、`restart`、`dump`、`check`、`reloadconfig` 和 `reloadmode` 的結果都和 Paper 相同。拿來載入與卸載的外掛有 Chunky、EssentialsX、WorldEdit、WorldGuard、VaultUnlocked 和 GSit。伺服器開好之後才放進去的 jar 也能載入。

測試環境沒有網路，所以有兩件事還沒確認：

- `check` 要連到外部網站查新版本，兩邊都回答查不到。
- LuckPerms 啟動時要下載函式庫，兩邊都啟動失敗，還沒測到它正常運作時的重新載入。

## 舊版用戶端

舊版用戶端可以透過 ViaVersion、ViaBackwards 與 ViaRewind 連線。用協定轉換程式模擬 1.8、1.12.2、1.16.5、1.20.1 與 1.21.4 的用戶端，登入、挖掘與放置方塊、使用箱子、打鬥、傳送與死亡重生的結果都和 Paper 相同；還沒有用真正的舊版遊戲測過。

## 自動改成排隊的外掛

有些外掛標示支援區域執行緒，直接執行時卻會少做事或出錯。測出來的 8 個預設改成排隊執行，結果和 Paper 相同：

| 外掛 | 直接執行時 |
| --- | --- |
| ArmorStandEditor | 鎖定的盔甲座不會用發光顏色標示 |
| ClearLag++ | 不能用指令卸載區塊，也不能自動卸載 |
| DeluxeHub | 隱身與隱藏玩家對其他區域的玩家無效 |
| GSit | 好幾個區域的玩家同時換姿勢會出錯，之後不能重新載入或停用 |
| MythicMobs | 對全世界玩家施放的部分技能只對同一個區域的玩家有效 |
| SellGUI | 不能用指令重新載入設定 |
| Towny | 權限選單不能新增玩家 |
| WorldEdit | 修改其他區域的方塊沒有作用，也不能重生地形或移除實體 |

啟動時主控台會說明。`plugins.queue-known` 可以整個關閉，`plugins.native` 可以逐一改回直接執行。從 CanvasMC 換過來時預設關閉。

代價是它們工作時其他區域要等待。WorldEdit 一次修改約 100 萬格時，其他區域停了約 2.6 秒，和 Paper 相近；改回直接執行就不會停，但不能修改其他區域。其他外掛可能還有同樣的情況。

## 已知問題

- **外掛又多又重時仍然會卡。** 48 名假玩家搭配 41 個外掛時是 8.0 TPS，Paper 是 3.3。外掛一次排進太多同步工作時會分批做，只有那個外掛落後。單獨一件做很久的同步工作不能拆開，所有區域都要等它做完。數字見[效能量測](benchmarks.zh-TW.md#外掛又多又重時)。
- 排隊的外掛越忙，其他區域等待的時間越長，多核心的好處就越少，見[設計第 8.6 節](design.zh-TW.md#86-成本)。
- Folia For All 與 UniversalFolia 做的事 LightCone 已經內建，可以拿掉。Folia For All 留著也不會讓伺服器停止。
- 外掛把伺服器的外掛管理員換成別的類別時，JVM 會直接當掉，CanvasMC 也一樣。

外掛開發者要注意的差異，見[設計第 11.2 節](design.zh-TW.md#112-外掛要注意的差異)。

## 相關設定

- 平常什麼都不用設定。沒有標示支援區域執行緒的外掛會自動排隊，有標示支援的照自己的 Folia 做法執行。
- 標示支援、但在這裡行為不對的外掛，可以把名稱加進 `plugins.queued`，讓它也排隊。
- 關閉 `plugins.allow-unsupported` 後，和 Folia 一樣只載入標示支援的外掛。

完整說明見[設定說明](configuration.zh-TW.md)。外掛 API 的逐項比對見[外掛 API 測試](../compat/plugin-api/README.zh-TW.md)。
