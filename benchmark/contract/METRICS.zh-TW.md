# 指標計算規格

[<kbd>English</kbd>](METRICS.md) <kbd><b>繁體中文</b></kbd>

輸入是 `players.ndjson`、`regions.ndjson`、`rigs.ndjson` 與 `run.json`，輸出是 `summary.json`。所有計算都在單一 step 內進行，之後才算跨 step 的 `derived`。

共同規則：

- 使用倍精度浮點數，過程與輸出都不四捨五入。核對時容許誤差 0.000001。
- **中位數**：排序後取中間值；偶數個時取中間兩個的平均。
- **MSPT 的百分位數（包含 P50）**：nearest-rank。n 個值由小到大排序，第 p 百分位是第 `⌈p ÷ 100 × n⌉` 個。
- 沒有資料時是 `null`，不補 0，也不補 20。

## 1. 玩家資料怎麼取樣

`bench-metrics` 為每位玩家維護一個計數器，玩家每經歷一個 tick 加 1，並記下該 tick 所在的 region。獨立執行緒在每格的邊界讀取計數器，相減得到 `ticks`；`seconds` 是兩次讀取之間單調時鐘的實際間隔。

每格、每位在該格內曾經在線上的玩家寫一行：

| 情況 | 處理 |
| --- | --- |
| 整格都在線上 | `seconds` 約為 5 |
| 格中加入 | 從第一次 tick 起算 |
| 格中離線 | 算到離線為止，之後的格不再有這位玩家 |
| 所在 region 停住 | 計數器不動。`ticks` 為 0，`seconds` 照算，`regionId` 是最後一次 tick 的 region |
| 換 region | 計數器跨 region 連續累加，傳送期間的停頓也算在內。`regionId` 是最後一次 tick 的 region，`regionChanges` 是格內變更次數 |

## 2. region 資料怎麼取樣

獨立執行緒每 500 毫秒取一次所有 region 的快照，每格的頭尾各一次，相鄰兩格共用邊界上的快照。每格、每個在該格任一快照中出現的 region 寫一行：

- `seconds`：格內第一次到最後一次看到它的間隔。只看到一次時為 0。
- `ticks`：這兩次快照之間 tick 計數的差。
- `isNew`：格內第一次快照時不存在。`isGone`：格內最後一次快照時不存在。
- `players`：各次快照的最大值。`entities`、`chunks`：最後一次看到的值。
- `msptSamples`：在 `seconds` 涵蓋的期間（格內第一次到最後一次看到它）結束的每個 tick 的耗時，不要求順序，數量不超過 `ticks + 1`。跨越多格的長 tick 記在結束的那一格。`msptP50`、`msptP95`、`msptMax` 由它算出；空陣列或 `null` 時三者都是 `null`。
  - 耗時只算 tick 本身，不含兩個 tick 之間執行的工作，例如區塊任務。
  - 格中才出現或消失的 region，在這段期間以外結束的 tick 不寫進檔案，元件要在 log 記下沒計入的數量。
- `util`：`min(1, msptSamples 總和 ÷ (seconds × 1000))`；`seconds` 為 0，或 `msptSamples` 是空陣列或 `null` 時是 `null`。它是 tick 本身佔用的時間比例，會低於執行緒的實際使用率。

| 情況 | 處理 |
| --- | --- |
| 分割 | 新 region 使用新 id。原 id 消失就標 `isGone`；仍存在就繼續用原 id |
| 合併 | 留下的 region 沿用原 id，消失的標 `isGone` |
| 停住不動 | 快照仍看得到它，`ticks` 為 0，TPS 就是 0。不可以沿用上一次的 TPS |
| 沒有玩家 | 照常寫，`players` 為 0 |
| 沒有 region 的伺服器 | 每格一行，`regionId` 為 `server`，`ticks` 是伺服器 tick 數 |
| 處理全域工作的特殊排程單位 | 不寫 |

region id 在同一次啟動內不可以重複使用。玩家的 `regionId` 必須出現在同一格的 `regions.ndjson`；快照漏掉存在不到 500 毫秒的 region 時，由玩家計數器補寫一行，`seconds` 與 `ticks` 為 0，`msptSamples` 是空陣列，`isNew` 與 `isGone` 都是 `false`，不算進出現與消失的次數。

`players` 是最大值，所以各 region 的 `players` 加總可能超過線上人數，不可以拿來算人數。

## 3. 基本定義

- **合格**：`seconds ≥ 2.5`（半格，包含剛好 2.5）。玩家與 region 都適用，不合格的行不參與任何 TPS 計算。
- **TPS**：`min(20, ticks ÷ seconds)`。追趕造成的超過 20 不加分；原始值可以從 `ticks` 與 `seconds` 還原。
- **B**：量測時段應有的格數，等於 `measureSeconds ÷ 5`。

`summary.json` 的 `buckets`：`expected` 是 B；`players`、`regionsWithPlayers`、`regionsAll` 分別是至少有一位合格玩家、一個合格且有玩家的 region、一個合格 region 的格數。

## 4. 每個 step 的指標

### 體感 TPS `perceivedTps`

```text
格 b 的值  P(b) = 該格所有合格玩家 TPS 的平均
step 的值       = P(b) 的平均，只計有合格玩家的格
```

`perceivedTpsByRegion` 用同樣的公式，但玩家的 TPS 換成同一格中 `regionId` 對應的 region TPS。該 region 不合格時，這位玩家不列入這一格。兩者平常相同；玩家正在跨 region 或 region 剛分割時會不同。以 `perceivedTps` 為主。

### TPS 過低的玩家比例 `laggedPlayerRatio`

```text
L(b)      = 該格 TPS < 15 的合格玩家數 ÷ 合格玩家數
step 的值 = L(b) 的平均，只計有合格玩家的格
```

剛好 15 不算過低。

### 最差 region TPS `worstRegionTps`

分兩組計算：`withPlayers` 只看 `players > 0` 的合格 region（主要），`all` 看所有合格 region。

```text
格 b 內把 region 的 TPS 由小到大排成 r1 ≤ r2 ≤ …
rank[k](b)        = rk
meanOfWorst[k](b) = (r1 + … + rk) ÷ k
k = 1、5、10、20；該格的 region 不足 k 個時，這一格沒有值

step 的值 = 有值的格的中位數；有值的格少於 B 的一半時為 null
min       = 所有格的 r1 中最小的
```

- 剛好一半可以計算。
- 不足 k 個時不可以用其他 region 或 20 補滿。
- 沒有 region 的伺服器只有 k = 1 有值，等於伺服器 TPS，報表要註明意義不同。

### 分組 `groups`

`run.json` 的 `load.groups` 決定每位 bot 屬於哪一組。每一組只用自己的玩家計算：

- `perceivedTps`、`laggedPlayerRatio`：公式同上。
- `perceivedTpsMedian`：P(b) 的中位數。
- `msptP50`、`msptP95`、`msptP99`、`msptMax`：每格找出該組合格玩家的 `regionId`，把這些合格 region 的 `msptSamples` 全部合併後計算。同一格的同一個 region 只算一次。

### 輔助指標 `aux`

| 欄位 | 定義 |
| --- | --- |
| `msptP50`～`msptMax` | 所有合格且有玩家的 region 的 `msptSamples` 合併後計算 |
| `regionCountMedian` | 每格合格 region 數的中位數；完全沒有資料時為 `null` |
| `regionsCreated`、`regionsGone` | `isNew`、`isGone` 為 `true` 的行數，包含不合格的行 |
| `serverCpuCores`、`loadgenCpuCores` | 量測時段內 `os.ndjson` 非 `null` 值的平均，單位是邏輯處理器數 |
| `gcPauseTotalMs`、`gcPauseP99Ms` | 在量測時段內開始的 stop-the-world GC 暫停的總和與第 99 百分位 |
| `allocationMbPerSec` | 量測時段內配置量 ÷ 秒數，由 GC 紀錄推算 |
| `heapAfterGcMb` | 量測時段內每次 GC 後 heap 使用量的中位數 |

要合併的行只要有一個 `msptSamples` 是 `null`，該組 MSPT 就全部是 `null`。GC 欄位沒有資料時為 `null`；量測時段內沒有 GC 時，`gcPauseTotalMs` 是 0，`gcPauseP99Ms` 與 `heapAfterGcMb` 是 `null`。不可以把各格的 P95 平均當成整段的 P95。

### 分離狀態與裝置 `outcome`

以 `load.groups` 的前兩組判斷。每一格分別收集兩組合格玩家的 `regionId`：

- 沒有共同的 id：該格是 `separated`。
- 有任何共同的 id：該格是 `merged`。
- 任一組沒有合格玩家：略過該格。

`separationState`：全部相同就是該狀態，否則是 `mixed`；沒有可用的格為 `null`。`merges` 是相鄰可用格由 `separated` 變成 `merged` 的次數，`splits` 相反。

`rigsPass`：這個 step 的所有裝置都通過第 6 節的裝置規則才是 `true`；沒有裝置的情境是 `null`。

## 5. 跨 step 的結果 `derived`

不適用的欄位為 `null`。計算與 step 的執行順序無關。

**S1b `separation`**，`approach` 與 `retreat` 分開計算：

- `minSeparatedChunks`：由最大距離往下找，連續為 `separated` 的最後一個距離。最大距離就不是 `separated` 時為 `null`。
- `maxMergedChunks`：狀態不是 `separated` 的最大距離，沒有則為 `null`。`mixed` 視為還沒分開。

**S2 `maxEntityCount`**：由最小數量往上找，`groups.hotspot.perceivedTps` 連續達到門檻（≥ 15、≥ 19.5）的最後一個數量。最小數量就沒達到時為 `null`。

**S3 `fullSpeedDistanceChunks`**：由最大距離往下找，連續符合「`groups.neighbor.perceivedTpsMedian` ≥ 19.5 且 `rigsPass` 為 `true`」的最後一個距離。

只要中間有一級不合格就停止，之後再合格也不採計。

## 6. 正確性

### 裝置

令 N = `ticks`、C = `count`、T = `periodTicks`，S = 該裝置所屬組每位玩家在這個 step 的 `ticks` 總和的中位數。兩項都要成立：

1. `|C × T − N| ≤ T`，也就是計數與應有次數相差不超過 1。失敗原因 `count_mismatch`。
2. `N ≥ 0.9 × S`。玩家正常 tick、裝置卻停住時，第 1 項會誤判為正確，所以要另外檢查。失敗原因 `frozen`。

應有的裝置沒有對應的行時，失敗原因是 `missing`，`rigsPass` 為 `false`。應有數量 = 兩組 × (`clocksPerSite` + `hoppersPerSite`)。同時符合多種原因時，依 `missing`、`frozen`、`count_mismatch` 的順序記第一個。

### `correctness.json`

| 檢查 | 適用 | 通過條件 |
| --- | --- | --- |
| `items` | S8 | 每種 `trackedItems` 在存檔中的總數等於清單。來源包含容器、掉落物、玩家背包與游標、生物攜帶 |
| `entities` | S8 | 清單中每個 UUID 剛好出現一次，也沒有清單以外的同類生物 |
| `clocks`、`hoppers` | S3、S8 | 每個 step 的每個裝置都通過 |
| `churn` | S8 | 所有 step 的 `merges`、`splits` 總和達到 `minMerges`、`minSplits`。沒有 region 的伺服器為 `null` |

- `churn` 不足時是 `inconclusive`，不是 `fail`：表示沒有測到要測的情況。
- 存檔無法讀取，或伺服器沒有正常停止時，`items` 與 `entities` 是 `inconclusive`，數量填 `null`。
- 整體 `status`：任一項 `fail` 就是 `fail`；否則任一項 `inconclusive` 就是 `inconclusive`；其餘為 `pass`。
- `summary.json` 的 `correctness.failedChecks` 列出 `status` 不是 `pass` 的項目。

## 7. 環境有效性

以下只看環境，不看 TPS，避免挑選結果。`checks` 要記錄實際值，量不到時 `value` 與 `pass` 為 `null`。

| `validity.checks` 欄位 | 計算範圍：所有量測時段 | 通過條件 | 未通過的代碼 |
| --- | --- | --- | --- |
| `backgroundCpuMedianPct` | 其他程序 CPU 的中位數 | ≤ 10 | `background_cpu` |
| `backgroundCpuP95Pct` | 同上，第 95 百分位（nearest-rank） | ≤ 25 | `background_cpu` |
| `canaryDriftPct` | 固定工作量在 run 前後的耗時，與當日基準相差的較大者 | ≤ 5 | `canary_drift` |
| `availableMemoryMinMb` | `availableMb` 最小值 | ≥ 1536 | `low_memory` |
| `hardFaultSeconds` | `pagesInputPerSec` 連續大於 500 的最長秒數 | ≤ 10 | `hard_faults` |
| `cpuFrequencyDriftPct` | 前後各 30 秒 `cpuPerfPct` 平均的差異比例 | ≤ 5 | `cpu_frequency_drift` |
| `loadgenMinMovesPerSec` | 每個 step 的 `minMovesPerSec` 的最小值 | ≥ 19.5 | `loadgen_rate` |
| `clientDisconnects` | `client_error` 斷線次數 | ≤ 0 | `bot_disconnect_client` |

```text
其他程序 CPU（%）= cpuTotalPct − 100 × (serverCpuCores + loadgenCpuCores + harnessCpuCores) ÷ logicalCores
小於 0 時以 0 計；程序的值是 null 時略過該秒
```

比較時：

- `invalid` 的 run 不列入比較，整對重跑。只在某個 arm 反覆發生的 `invalid` 要當成結果回報。
- `failed` 的 run 不列入配對差，但要列出每個 arm 的失敗次數。中途離線會讓 TPS 過低的玩家從分母消失，數字可能反而變好，所以失敗的 arm 不可以宣稱改善。
- 同一個 jar 沒有通過 S8 時，不可以宣稱效能改善。

## 8. 手算案例

`metrics-cases/<案例>/` 包含：

- `case.json`：情境代號、分組，以及每個 step 的編號、格數 B 與參數。
- `players.ndjson`、`regions.ndjson`、`rigs.ndjson`（有裝置才有）。
- `expected.json`：`summary.json` 的部分欄位。只比對有寫出來的欄位。

為了方便手算，`msptSamples` 刻意只放幾個值，04 以外的案例都是空陣列。案例 05 只列出部分裝置，`case.json` 也沒有裝置數量，所以不套用第 6 節的 `missing` 判定。

### 01-edge-cases

三格，`groupA` 是 b0000、b0001，`groupB` 是 b0002、b0003。

| 格 | 發生的事 | 玩家 TPS | 體感 TPS | 依 region | 過低比例 |
| --- | --- | --- | --- | --- | --- |
| 0 | `w0:3` 沒有玩家，10 TPS | 20、20、12、12 | 16 | 16 | 2/4 |
| 1 | `w0:2` 在 2 秒時分割成 `w0:4`、`w0:5`；`w0:3` 停住；`w0:1` 追趕到 21 | 20、20、13、16 | 17.25 | (20+20+15+20)/4 = 18.75 | 1/4 |
| 2 | `w0:1` 停住；b0001 在 2 秒時離線；b0003 換到 `w0:4` | 0、—、15、18 | 11 | (0+15+15)/3 = 10 | 1/3 |

- 體感 TPS = (16 + 17.25 + 11) ÷ 3 = 14.75。
- 依 region = (16 + 18.75 + 10) ÷ 3 = 14.916667。
- 過低比例 = (1/2 + 1/4 + 1/3) ÷ 3 = 13/36 = 0.361111。第 2 格的 b0002 剛好 15，不算過低。
- 第 1 格的 `w0:2` 只有 2 秒，不合格；`w0:4` 是 45 ÷ 3 = 15，`w0:5` 是 60 ÷ 3 = 20。
- 最差 region（有玩家）：各格 12、15、0，中位數 12，最小 0。
- 最差 region（全部）：各格 10、0、0，中位數 0，最小 0。
- 每格合格 region 數是 3、4、4，中位數 4；k = 5 以上都是 `null`。

### 02-worst-ranks

| 格 | 有玩家的 region TPS | 沒有玩家的 region TPS |
| --- | --- | --- |
| 0 | 2、4、6、8、10、20 | 1、3、5、7 |
| 1 | 4、6、8、10、12、20 | — |
| 2 | 5、10、15、20 | — |

- `withPlayers`：第 1 名是 2、4、5，中位數 4。第 5 名是 10、12，第 2 格沒有值，中位數 11。最差 5 名平均是 6、8，中位數 7。
- `all`：第 1 名是 1、4、5，中位數 4。第 5 名是 5、12，中位數 8.5。最差 5 名平均是 3、8，中位數 5.5。第 10 名只有第 0 格有值，1/3 不到一半，所以是 `null`。
- 體感 TPS = (50/6 + 60/6 + 50/4) ÷ 3 = 185/18 = 10.277778。
- 過低比例 = (5/6 + 5/6 + 2/4) ÷ 3 = 13/18 = 0.722222。

### 03-separation

`approach` 依序是 128 分開、96 一半分開一半合併、80 合併；`retreat` 是 96 合併、112 分開、128 分開。

- `approach`：`minSeparatedChunks` 128，`maxMergedChunks` 96。
- `retreat`：`minSeparatedChunks` 112，`maxMergedChunks` 96。

### 04-mspt-and-max-load

- 5000 隻時，`hotspot` 的樣本合併後是 100、150、200、250、300、400。P50 是第 ⌈3⌉ 個 = 200，P95 是第 ⌈5.7⌉ 個 = 400。
- `control` 是 10、20、30、40。P50 = 20，P95 = 40。
- 兩組合併有 10 個值，P50 是第 5 個 = 100，P95 是第 10 個 = 400。沒有玩家的 `w0:3` 有一個 999，不列入。
- `hotspot` 在 1000、2000、5000 隻時是 20、16、10 TPS，所以門檻 15 的答案是 2000，門檻 19.5 的答案是 1000。

### 05-neighbor-and-rigs

執行順序是 80、128、48、96，計算時依距離排序。

| 距離 | 鄰居 TPS | 裝置 | 是否合格 |
| --- | --- | --- | --- |
| 128 | 20 | 全部正確 | 是 |
| 96 | 19.6 | 全部正確 | 是 |
| 80 | 20 | 鄰居時鐘 100 tick 應有 5 次，只有 3 次：`count_mismatch` | 否 |
| 48 | 10 | 鄰居時鐘 tick 與計數都是 0，玩家有 50 tick：`frozen` | 否 |

`fullSpeedDistanceChunks` = 96。
