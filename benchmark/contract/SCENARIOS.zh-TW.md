# 情境定義

[<kbd>English</kbd>](SCENARIOS.md) <kbd><b>繁體中文</b></kbd>

每個情境的參數檔是 `scenarios/<id>.default.json`，格式見 `schemas/scenario-<id>.schema.json`。保留但還沒定義的代號：`S1a`、`S3b`、`S4`、`S5`、`S6`、`S7`。

## 1. 共同規則

### 距離設定

| `profile` | 視距 | 模擬距離 | 用途 |
| --- | --- | --- | --- |
| `D7-4` | 7 | 4 | 主要設定，所有情境都要跑 |
| `D7-3` | 7 | 3 | 觀察模擬距離的影響。S2、S3 要把 `spreadChunks` 改為 7，S3、S8 要把 `towardOtherChunks` 改為 2 |
| `D10-4` | 10 | 4 | 觀察視距的影響 |

伺服器的 view distance、simulation distance 與 bot 送出的 view distance 都要等於這裡的值。

### 座標

- 世界是原版預設的超平坦地形，草地在 y = −61，不生成結構；不符合時 `build` 失敗。兩組玩家沿 X 軸配置。第一組玩家的中心區塊是 `(offsetChunks, 0)`，第二組是 `(offsetChunks + 距離, 0)`。「距離」依情境取 `separationChunks` 或 `controlSeparationChunks`。
- `offsetChunks` 改變玩家相對於 16 區塊格線的位置。同樣的距離在不同位移下可能得到不同結果，所以要分開測。
- 組內第 i 位玩家站在中心區塊內的 `x = 區塊起點 + 4 + 2 × (i mod 4)`、`z = 區塊起點 + 4 + 2 × ⌊i ÷ 4⌋`，站在地面上。
- 玩家依 `groups` 的順序連續編號。例如 S3 的 `machine` 是 `b0000`～`b0003`，`neighbor` 是 `b0004`～`b0011`。

### 世界與玩家

- 時間、天氣固定；停用自然生成、隨機 tick、生物破壞方塊與火勢蔓延。
- `bench-scenario` 取消所有不是自己觸發的生物生成，也取消掉落物消失。
- 測試生物設為 persistent 且無敵，不會消失、死亡或繁殖，保留 AI。
- 玩家無敵。`creative` 用來避免生物追擊玩家；S8 使用 `survival`，因為 `creative` 背包滿時撿起的物品會消失。
- `seed` 決定生物的初始位置與順序。伺服器內部的亂數不受控制，所以只有起點可以重現。

### 生物數量分配

`entityMix` 的每一種先取 `⌊總數 × weightPct ÷ 100⌋`，剩下的全部加到第一種。生物均勻分散在以該組為中心、邊長 `spreadChunks` 的正方形區塊範圍，外圍有生物無法越過的牆。

`villagersPerPoiSet` 為 n 時，每 n 名村民放一組床與工作站，除不盡時無條件進位；0 代表不放。黃金世界依所有 step 中最大的村民數放置。

### 伺服器設定

所有 arm 必須明確寫出相同的值，不靠各伺服器的預設：

| 設定 | 值 |
| --- | --- |
| `online-mode`／監聽位址 | `false`／只綁 `127.0.0.1` |
| `network-compression-threshold` | `-1` |
| `sync-chunk-writes` | `false`。同步寫入會讓硬碟速度影響結果，關閉伺服器也可能超過時限 |
| 內建的 spark：`paper-global.yml` 的 `spark.enabled` | `false`。它會在背景取樣，各伺服器的支援程度也不同 |
| 漏斗搬運間隔／每次數量 | 8 tick／1 個 |
| 漏斗移動事件 | 開啟 |
| `entity-activation-range` 的 animals、monsters、villagers | 32 |
| `entity-activation-range` 的 misc | 16 |
| `max-entity-collisions` | 8 |
| 玩家區塊延遲卸載 | 10 秒 |
| 擠壓傷害上限 | `maxEntityCramming`；S1b、S8 為 0 |

`paper-global.yml` 沒有設定 `spark.enabled` 時，視為沒有關閉。runner 在啟動前檢查 `sync-chunk-writes` 與 `spark.enabled`，不符合就不執行。

region tick 執行緒數記在 `run.json` 的 `server.tickThreads`，必須明確設定，不使用自動值。

### 檢查項目

| 名稱 | `expected`／`actual` | 量測前 | 量測後 |
| --- | --- | --- | --- |
| `structure_hash` | 雜湊字串 | 全部 | — |
| `player_count` | 人數 | 全部 | 全部 |
| `positions` | 離預定位置 2 格以內的人數。移動方式是 `square` 時，以方形路徑上最近的一點為準 | 全部 | — |
| `entity_count` | 生物數。S2、S3 容許 `entityCountTolerance` 的比例誤差，S8 必須相等 | S2、S3、S8 | S2、S3 |
| `groups_separate` | `true`／兩組是否分屬不同 region | S2、S8 | — |
| `rigs_running` | 裝置數／已經開始運作的裝置數 | S3、S8 | — |

沒有 region 的伺服器，`groups_separate` 的 `pass` 填 `null`。S8 量測後不檢查生物數，數量不符要由 verifier 判為失敗，不能變成無效。

## 2. S1b：最短分離距離

**目的**：兩組玩家相隔多遠時分屬不同 region。

- 兩組各 4 人站著不動，每組周圍 5×5 區塊內有 `entitiesPerGroup` 隻生物，沒有圍牆。
- `groupA` 固定，每個 step 傳送 `groupB`；`groupB` 的生物移除後在新位置重新生成。
- 先執行 `approach`（由遠到近，找合併距離），再執行 `retreat`（由近到遠，找分開距離）。`retreat` 的起點是 `approach` 的最後一個 step。
- `variants` 提供三種 `offsetChunks`。不同位移的結果分開報告，不取平均。

**結果**：`derived.separation`。最遠的距離仍然合併時，結果是 `null`，代表階梯範圍不夠，不代表 0。

這個情境只回答切區距離，不能拿來宣稱 TPS 改善。

## 3. S2：單一熱點

**目的**：大量生物集中時，同一個 region 能承受多少，以及遠處玩家是否受影響。

- `hotspot` 4 人站在生物群中央；`control` 4 人在 `controlSeparationChunks` 之外，周圍沒有生物。
- 每個 step 把生物補到 `entityCount`，已經存在的生物保留。
- 不要求 `hotspot` 只對應一個 region：把熱點拆開平行處理也是合理的改進。

**結果**：`derived.maxEntityCount`，以及各 step 的 `groups.hotspot`、`groups.control`。

正式比較（`full`）時，把 `steps` 縮成事先選定的一級，`measureSeconds` 改為 300。這是不同的參數組，不可以和階梯測試的結果合併。

## 4. S3：鄰居干擾

**目的**：高負載機器旁的普通玩家要離多遠才能維持全速，而且附近的裝置仍然正確運作。

- `machine` 4 人站在 `machineEntityCount` 隻生物中央，布置與 S2 的熱點相同；`neighbor` 8 人站在 `separationChunks` 之外，周圍沒有生物。
- 機器不動，每個 step 傳送 `neighbor`。
- `stepOrder` 是 `shuffled`：runner 用 `comparison.seed` 打亂一次，寫進 `comparison.stepOrder`，所有 run 共用。打亂的方法不限，以寫下的順序為準。
- 兩組各有一套計數裝置（第 6 節）。黃金世界包含所有距離需要的裝置，只計算目前 step 的那一套。

**結果**：`derived.fullSpeedDistanceChunks`。TPS 達標但計數錯誤的距離不算通過。沒有 region 的伺服器通常是 `null`。

## 5. S8：正確性

**目的**：強制合併與分割之後，物品、生物與紅石時序仍然正確。只判定通過或失敗，不比快慢。

- `siteA`、`siteB` 各 4 人，相隔 `separationChunks`，整段時間站著不動。兩地各有一套計數裝置與 `trackedMobs.perSite` 隻生物，生物用圍牆限制在 5×5 區塊內。
- `shuttle` 的第 i 人輪流出現在兩個位置：分開階段站在 `siteA` 中心；橋接階段傳送到 `siteA` 往 `siteB` 方向 `bridgeOffsetsChunks[i]` 個區塊處，讓兩地合併。
- 從 `measureStartT` 開始，重複「分開 `apartSeconds` 秒 → 橋接 `bridgeSeconds` 秒」，直到量測時段結束。
- 每位 `shuttle` 一開始有 `stacksPerPlayer` 疊 `itemDrop.item`，每疊 `stackCount` 個。每 `everySeconds` 秒丟出一整疊，之後自然撿回。`shuttle` 在分開階段會和 `siteA` 的玩家站在一起，所以丟出的物品只有原主人能撿。身上沒有物品時略過。
- 傳送由外掛執行，不靠 bot 走路。
- 量測後停止丟物品，再正常關閉伺服器。

**`manifest.json`**：在 `step_ready` 之前寫入。`trackedItems` 是外掛放進世界的總數：漏斗物品 = 裝置數 × `hopperItemsPerRig`，丟撿物品 = `shuttle` 人數 × `stacksPerPlayer` × `stackCount`。世界其他地方不可以有這兩種物品。`trackedEntities` 列出每隻生物的 UUID，不含玩家與掉落物。

**verifier**：伺服器正常停止後離線掃描存檔，不使用線上計數。判定方式見 [METRICS.md](METRICS.zh-TW.md) 第 6 節。

## 6. 計數裝置

`rigs` 的每一套包含 `clocksPerSite` 個時鐘與 `hoppersPerSite` 個漏斗迴圈。

- **位置**：該組中心往另一組方向 `towardOtherChunks` 個區塊，放在同一個區塊內，高度比地面高 `offsetYBlocks` 格，生物碰不到。用意是放在面向另一組、但仍在模擬距離內的地方。
- **時鐘**：每 `clockPeriodTicks` 個 tick 剛好產生一次上升緣。建議用中繼器迴圈。`count` 是指定輸出點由沒有訊號變成有訊號的次數。
- **漏斗迴圈**：兩個漏斗互相面對，物品在兩者之間來回，不會搬完。開始時放入 `hopperItemsPerRig` 個 `hopperItem`；兩個漏斗共 10 格，要留 1 格空位才搬得動，所以上限是 9 疊（一疊 64 個時是 576 個）。`count` 是其中一個指定漏斗搬出的物品數，正常時每 8 tick 搬 1 個。
- **`ticks`**：在裝置所在位置以 region 排程每 tick 加 1。region 合併或分割後必須繼續累加，不可以歸零。
- 計數從第一個 `t ≥ measureStartT` 的 tick 開始，到第一個 `t ≥` 量測時段結束的 tick 為止。
- `rigId` 是 `<種類>-<組名>-<兩位數編號>`，例如 `clock-siteA-03`。每個 step 每個裝置寫一行，沒有動也要寫。

情境外掛必須先在沒有 region 的伺服器上通過這些計數。那裡就不通過時，錯在裝置，不在受測伺服器。
