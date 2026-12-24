# 外掛相容性

[<kbd>English</kbd>](compatibility.md) <kbd><b>繁體中文</b></kbd>

沒有標示支援區域執行緒的 Paper 外掛不用修改就能載入。這些外掛輪流執行，同一時間只有一個外掛的程式碼在跑，做法見[設計第 8 節](design.zh-TW.md#8-外掛相容層)。

是否相容，是把同一個外掛放到 LightCone 與 Paper 26.3 上各跑一次，再比對結果。下面的數字只代表測過的動作，外掛大部分的功能還沒有測過。

## 六類外掛

目標是前四類都能用。CanvasMC 自己的外掛 API 目前不打算做，因為很少公開外掛用到：2026-12-25 在 GitHub 上搜尋，大約只有 15 個外掛專案，而 Modrinth 上標示支援 Folia 的外掛有 4,128 個。

| 種類 | 目前 | 怎麼執行 |
| --- | --- | --- |
| Bukkit 外掛 | 可以用 | 輪流執行 |
| Paper 外掛 | 可以用 | 輪流執行 |
| 適配過 Folia 的外掛 | 可以用 | 直接在各個區域執行，少數[預設排隊](#自動改成排隊的外掛) |
| 專門寫給 Folia 的外掛 | Folia 的 API 都在，但還沒有專門測過 | 直接在各個區域執行 |
| 適配過 CanvasMC 的外掛 | 部分可以用，只有 CanvasMC 才有的功能不會生效 | 同時標示支援 Folia 的直接執行，只標示 `canvas-supported` 的輪流執行 |
| 專門寫給 CanvasMC 的外掛 | 不支援，因為沒有 CanvasMC 自己的外掛 API | |

下面的測試是和 Paper 比對。測過的公開外掛裡，約三分之一標示支援 Folia。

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
- 168 個裡有 115 個和 Paper 完全相同。其餘 53 個都逐一查過：32 個是時間點、隨機或先後順序造成的，8 個重跑後和 Paper 相同，11 個是設計上的差異，2 個是我們的問題，已經修好：PvPManager 停服時可能沒有存玩家資料，IridiumSkyblock 建立空島比 Paper 慢很多。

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

## 舊版客戶端

舊版客戶端可以透過 ViaVersion、ViaBackwards 與 ViaRewind 連線。用協定轉換程式模擬 1.8、1.12.2、1.16.5、1.20.1 與 1.21.4 的客戶端，登入、挖掘與放置方塊、使用箱子、打鬥、傳送與死亡重生的結果都和 Paper 相同；還沒有用真正的舊版遊戲測過。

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

啟動時主控台會說明。`plugins.queue-known` 可以整個關閉，`plugins.native` 可以逐一改回直接執行。

代價是它們工作時其他區域要等待。WorldEdit 一次修改約 100 萬格時，其他區域停了約 2.6 秒，和 Paper 相近；改回直接執行就不會停，但不能修改其他區域。其他外掛可能還有同樣的情況。

## 已知問題

- **外掛又多又重時，整台停住的時間比 Paper 長。** 48 名假玩家搭配 41 個外掛時，TPS 和 Paper 差不多，但每場停住最久的一次是 15.6 秒，Paper 是 6.9 秒。更早有一場停住約 37 秒，7 名玩家斷線。數字與原因見[效能量測](benchmarks.zh-TW.md#外掛又多又重時)，正在修。
- 排隊的外掛越忙，其他區域等待的時間越長，多核心的好處就越少，見[設計第 8.6 節](design.zh-TW.md#86-成本)。

外掛開發者要注意的差異，見[設計第 11.2 節](design.zh-TW.md#112-外掛要注意的差異)。

## 相關設定

- 平常什麼都不用設定。沒有標示支援區域執行緒的外掛會自動排隊，有標示支援的照自己的 Folia 做法執行。
- 標示支援、但在這裡行為不對的外掛，可以把名稱加進 `plugins.queued`，讓它也排隊。
- 關閉 `plugins.allow-unsupported` 後，和 Folia 一樣只載入標示支援的外掛。

完整說明見[設定說明](configuration.zh-TW.md)。外掛 API 的逐項比對見[外掛 API 測試](../compat/plugin-api/README.zh-TW.md)。
