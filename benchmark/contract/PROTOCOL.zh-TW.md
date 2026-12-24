# 控制協定

[<kbd>English</kbd>](PROTOCOL.md) <kbd><b>繁體中文</b></kbd>

runner 是唯一的主控。它控制三個元件：

| 元件 | 指令怎麼送 | 事件怎麼收 |
| --- | --- | --- |
| `scenario`（外掛 `bench-scenario`） | 伺服器 console：`bench-scenario <JSON>` | 伺服器 log 的 `BENCH <JSON>` |
| `metrics`（外掛 `bench-metrics`） | 伺服器 console：`bench-metrics <JSON>` | 伺服器 log 的 `BENCH <JSON>` |
| `loadgen` | stdin 每行一個 JSON | stdout 每行一個 JSON |

格式見 `schemas/<元件>-command.schema.json` 與 `schemas/<元件>-event.schema.json`。狀態與逾時的機器可讀版本是 `protocol/state-machine.json`；兩者不同時以該檔為準。

## 1. 傳輸規則

**console 指令**：指令名稱、一個空格、JSON。JSON 要壓成一行，任何位置都不可以有空白字元（包含字串內容）。外掛收到的參數如果不只一個，回覆 `bad_request`。只接受來自 console 的指令。

```text
bench-scenario {"seq":3,"cmd":"check","step":0}
```

**`BENCH` 事件**：外掛用自己的 logger 以 INFO 等級輸出 `BENCH ` 加上單行 JSON。JSON 只用 ASCII，其他字元寫成 `\uXXXX`，整行不超過 8 KiB。runner 對每一行 log 套用這個規則，忽略不符合的行：

```text
(?:^|\s)BENCH (\{.*\})\s*$
```

伺服器要關閉終端機色碼，避免控制字元混進 JSON。範例見 `examples/server-log.txt`。

**loadgen**：stdout 只能有事件 JSON，一般訊息寫到 stderr，每行輸出後立刻 flush。stdin 關閉時視同收到 `quit`，這時 `bye` 的 `seq` 是上一個 `seq` 加 1。

## 2. 啟動參數

伺服器 JVM：`-Dbench.runDir=<run 目錄>`、`-Dbench.runId=<runId>`、`-Dbench.t0UnixMs=<毫秒>`。兩個外掛都從 `<run 目錄>/scenario.json` 讀參數。

loadgen：

```text
--host 127.0.0.1 --port <port> --run-dir <run 目錄> --run-id <runId> --t0-unix-ms <毫秒>
```

`--host` 不是 loopback 位址時，loadgen 必須拒絕啟動。bot 名稱是 `b0000`、`b0001`……依編號連線。結束代碼：0 是送出 `bye` 後正常結束，2 是 `fatal`。啟動失敗的 `fatal` 送出後立刻結束；執行中的 `fatal` 停在 `FAILED`，等 `quit` 才結束。

## 3. 指令與回覆

1. 每個指令帶 `seq`。每個元件各自從 1 開始，每次加 1。
2. 每個指令最後一定有剛好一個帶相同 `seq` 的結束回覆：成功事件，或 `error`。
3. `measure` 在結束回覆之前，還要先回一個 `measuring`，表示已經排定。
4. `progress` 是可選的進度，不是結束回覆。
5. 同一個元件一次只能有一個未完成的指令。例外是 `abort`、`close`、`quit`，它們可以中斷進行中的指令。被中斷的指令要先以 `error`（`code` 為 `aborted`）結束，再回覆中斷指令的成功事件。
6. 沒有 `seq` 的是主動通知：`ready`、`sample`、`joined`、`player_left`、`fatal`。
7. `error.recoverable` 為 `true` 時，元件回到收到指令前的狀態，沒有留下副作用；為 `false` 時進入 `FAILED`。
8. `fatal` 表示元件無法繼續，直接進入 `FAILED`。在 `FAILED` 只接受 `abort`、`close`、`quit`。
9. 讀不到 `seq` 時：外掛回 `error`（`bad_request`），`seq` 填上一個加 1；`loadgen` 送 `fatal`。runner 對兩者的處理相同，都是 `harness_error`。

### `scenario`

| 指令 | 可用狀態 | 進行中 | 成功事件 → 新狀態 | 逾時 |
| --- | --- | --- | --- | --- |
| `build` | `READY` | `BUILDING` | `built` → `BUILT` | 1200 秒 |
| `prepare` | `READY` | `PREPARING` | `prepared` → `PREPARED` | 300 秒 |
| `step` | `PREPARED`、`STEP_READY`、`CHECKED`、`STEP_DONE` | `STEPPING` | `step_ready` → `STEP_READY` | 300 秒 |
| `check` | `STEP_READY`、`CHECKED` | `CHECKING` | `checked` → `CHECKED` | 60 秒 |
| `measure` | `CHECKED` | `ARMING` → `MEASURING` | `measured` → `STEP_DONE` | `measuring` 10 秒；`measured` 為量測時段結束後 60 秒 |
| `finish` | `PREPARED`、`STEP_READY`、`CHECKED`、`STEP_DONE` | `FINISHING` | `finished` → `FINISHED` | 120 秒 |
| `abort` | 除了 `BOOT` 與已結束的狀態 | `ABORTING` | `aborted` → `ABORTED` | 60 秒 |

- `build`：在空白世界放置所有 step 需要的方塊，不生成生物。只在製作黃金世界時使用。
- `prepare`：載入相關區塊，計算結構雜湊並和指令帶的 `structureSha256` 比對，不符時回 `structure_mismatch`。完成後釋放自己加的區塊 ticket。
- `step`：把玩家傳送到這個 step 的位置，並補足或移除生物。`step` 是執行順序，`scenarioStep` 是 `scenario.steps` 的索引。S8 在這裡寫出 `manifest.json`。
- `check`：檢查前提。`pass` 是所有 `pass` 不為 `null` 的項目都成立。`pass` 為 `false` 仍然是成功回覆，由 runner 決定中止。
- `measure`：在量測時段內執行該情境的動作與計數；量測時段結束後寫完 `rigs.ndjson` 再回 `measured`。S3、S8 以外的情境 `lines.rigs` 為 0。
- `finish`：停止所有由外掛觸發的動作，等掉落物落地。不清除生物與物品，關閉伺服器後的檢查要用；下一次 run 會還原黃金世界。
- `abort`：盡快停止，不保證留下可用的資料。

### `metrics`

| 指令 | 可用狀態 | 進行中 | 成功事件 → 新狀態 | 逾時 |
| --- | --- | --- | --- | --- |
| `watch` | `READY`、`WATCHING`、`IDLE` | `WATCH_PENDING` | `watching` → `WATCHING` | 30 秒 |
| `measure` | `WATCHING` | `ARMING` → `MEASURING` | `measured` → `IDLE` | `measuring` 10 秒；`measured` 為量測時段結束後 30 秒 |
| `close` | 除了 `BOOT` 與 `CLOSED` | `CLOSING` | `closed` → `CLOSED` | 30 秒 |

- `watch`：從回覆 `watching` 起，每 `windowSeconds` 秒送一個 `sample`，`window` 從 0 遞增。送出 `measuring` 之後就不再送 `sample`。
- `sample` 的 `regionCount` 與 `chunks` 是該段結束時的 region 數與區塊總數；`msptMedianMax` 是該段內每個有玩家的 region 各自的 `msptP50`（nearest-rank）中最大的一個，沒有資料時為 `null`。
- `measured`：所有行都寫進磁碟後才送出，`lines` 是這個 step 寫入的行數。
- 量測與回覆必須在獨立執行緒進行。伺服器卡住時，仍然要準時取樣並送出 `measured`。
- 只記錄名稱是 `b0000` 格式的玩家，其他人略過並在 log 警告一次。`ready` 之後才建立的世界不在 `server.worlds` 內，讀到它的 region 時回 `region_source_failed`。

### `loadgen`

| 指令 | 可用狀態 | 進行中 | 成功事件 → 新狀態 | 逾時 |
| --- | --- | --- | --- | --- |
| `join` | `READY` | `JOINING` | `bots_ready` → `JOINED` | 最後一個 bot 預定連線後 60 秒 |
| `path` | `JOINED` | `PATH_PENDING` | `path_set` → `JOINED` | 10 秒 |
| `measure` | `JOINED` | `ARMING` → `MEASURING` | `measured` → `JOINED` | `measuring` 10 秒；`measured` 為量測時段結束後 30 秒 |
| `leave` | `JOINED` | `LEAVING` | `left` → `LEFT` | 30 秒 |
| `quit` | 除了 `BOOT` 與 `EXITED` | `QUITTING` | `bye` → `EXITED` | 30 秒 |

- `join`：從編號 0 開始，每 `intervalMs` 毫秒連線一個，共 `count` 個。全部進入遊戲並回覆過第一次位置同步後送 `bots_ready`。任何一個 bot 連不上就回 `error`（`join_failed`，`recoverable` 為 `false`）；單一 bot 超過 55 秒沒有進入遊戲就算連不上。進入遊戲前斷線只回 `join_failed`，不另外送 `player_left`。
- `path`：設定所有 bot 的移動方式。錨點是伺服器最近一次同步給該 bot 的位置，所以傳送之後會自動以新位置為準。`square` 從錨點開始，依 +X、+Z、−X、−Z 各走 `sideBlocks` 格，每 50 毫秒前進 `blocksPerTick` 格，位置只由步數決定，沒有亂數，所以不需要種子。沒有收到 `path` 時為 `stand`。
- 每個 bot 每 50 毫秒送一次位置，站著不動也要送。`loadgen.ndjson` 的 `moves` 是該格內送出的位置封包數。
- `measured.minMovesPerSec` 是每個 bot 在整個量測時段的 `moves` 總和除以 `seconds` 總和，取最小值。
- 不自動重連。非預期斷線時送 `player_left`，並在 `loadgen.ndjson` 寫一行 `leave`。`measure` 仍繼續到量測時段結束。
- `loadgen.ndjson` 的 `rate` 每格、每個 bot 一行，只在量測時段內寫。bot 離線後仍然每格寫一行，`seconds` 只算在線上的時間。

## 4. `measure` 的時間對齊

runner 對三個元件送出內容相同（`seq` 除外）的 `measure`：

- `measureStartT` = 送出時的 `t` + 15000。
- 第 k 格是 `[measureStartT + k × 5000, measureStartT + (k + 1) × 5000)`。
- `buckets` = `measureSeconds` ÷ 5。

元件收到時，如果距離開始不到 500 毫秒，回 `start_in_past`（`recoverable` 為 `true`）。runner 不重試：其他元件可能已經排定，直接中止並記為 `harness_timeout`。

## 5. 一次 run 的流程

1. 建立 run 目錄，決定 `t0UnixMs`，寫 `scenario.json`，還原黃金世界，開始寫 `os.ndjson` 與 `control.ndjson`。
2. 啟動伺服器，等兩個外掛的 `ready`（180 秒）。比對 `scenarioId`、`scenarioVersion` 與 `serverKind`。
3. `scenario.prepare`。
4. 啟動 loadgen，等 `ready`（30 秒），送 `join`，再送 `path`（內容取自 `params.movement`）。
5. 對每個 step：
   1. `scenario.step`。
   2. `metrics.watch`，`windowSeconds` 取自 `timing.warmup`（step 0）或 `timing.settle`（其他 step）。
   3. 等到穩定（第 6 節）。
   4. `scenario.check`，`pass` 為 `false` 就中止。
   5. 同時對三個元件送 `measure`，等三個 `measured`。
6. `scenario.finish` → `loadgen.leave` → `loadgen.quit` → `metrics.close`。
7. console 送出 `stop`，等伺服器結束（120 秒）。
8. 寫 `run.json`，更新 `comparison.json`，接著執行 verifier 與報表工具。

製作黃金世界：啟動伺服器 → `scenario.build` → `metrics.close` → 停止伺服器 → 壓縮世界並計算 SHA-256。同一個 comparison 的所有 arm 必須使用同一份壓縮檔。`worldSha256` 是壓縮檔本身的雜湊，`structureSha256` 由外掛計算，只保證同一版外掛的結果可以互相比對。

## 6. 穩定判定

runner 看最近三個 `sample`，全部成立才算穩定：

1. 從 `watching` 起至少經過 `minSeconds`。
2. 三個 `regionCount` 相同。
3. `chunks` 的最大值與最小值相差不超過最大值的 1%。
4. `msptMedianMax` 都不是 `null`，且最大值與最小值相差不超過 `max(中位數 × 5%, 1 毫秒)`。

超過 `maxSeconds` 仍不穩定時：

- step 0：中止，記為 `invalid`，原因 `warmup_unstable`。
- 其他 step：照常量測，`run.json` 的 `settled` 記為 `false`。在合併邊界反覆變動本身就是結果。

## 7. 錯誤處理

| 情況 | `validity.status` | 原因代碼 |
| --- | --- | --- |
| 伺服器程序在 runner 送 `stop` 之前結束 | `failed` | `server_crash` |
| `stop` 之後 120 秒仍未結束 | `failed` | `server_hang` |
| 伺服器 log 出現 ERROR 或 FATAL 並附帶 stack trace，且不是由測試外掛記錄 | `failed` | `server_exception` |
| `player_left` 為 `kicked` 或 `connection_lost` | `failed` | `bot_kicked` |
| `player_left` 為 `client_error` | `invalid` | `bot_disconnect_client` |
| `checked.pass` 為 `false` | `invalid` | `precheck_failed` |
| `scenario` 的 `measured.pass` 為 `false` | `invalid` | `postcheck_failed` |
| 任一元件送出 `fatal`，或回覆 `error` | `invalid` | `harness_error` |
| 指令逾時，或 `start_in_past` | `invalid` | `harness_timeout` |
| 環境檢查未通過 | `invalid` | 見 [METRICS.md](METRICS.zh-TW.md) 第 7 節 |

- 同時符合多種情況時，所有代碼都寫進 `reasons`；只要有一個 `failed` 的代碼，狀態就是 `failed`。
- 伺服器結束會連帶造成斷線與逾時。`server_crash` 一定要列入，不可以只記斷線。
- 需要中止時：對 `scenario` 送 `abort`、對 `loadgen` 送 `quit`、對 `metrics` 送 `close`，再停止伺服器。伺服器沒有回應時，runner 只能強制結束自己啟動的程序。
- 沒有量完的 step 在 `run.json` 記為 `aborted`，還沒開始的記為 `skipped`。
- `loadgen` 沒有送出 `bye` 就結束時，runner 中止 run，記為 `invalid`、原因 `harness_error`，並在 `runner.log` 寫一行 `[<t>] harness_error：loadgen 提早結束，結束代碼 <代碼>`。這一行的格式固定。`--run-dir` 只有在這一行存在、狀態是 `invalid`、原因包含 `harness_error`，而且有 step 沒量完時，才接受 `loadgen` 的對話沒有收尾，包含最後的指令沒有回覆，或停在還沒離開的狀態。其他沒有收尾的對話一律是錯誤。
- `invalid` 的檔案要保留，並以 `attempt` 加 1 重跑整對，不可以只重跑其中一邊。

`error.code`：

| 代碼 | 意義 |
| --- | --- |
| `bad_request` | JSON 不符合 schema |
| `bad_state` | 目前狀態不接受這個指令 |
| `busy` | 前一個指令還沒結束 |
| `scenario_mismatch` | `scenario.json` 不存在、不合格，step 不存在，或伺服器的視距、模擬距離與 `profile` 不符（由 `scenario` 元件檢查） |
| `structure_mismatch` | 結構雜湊不符 |
| `start_in_past` | 量測開始時間太近或已過 |
| `spawn_failed`、`teleport_failed`、`join_failed` | 生成生物、傳送、連線失敗 |
| `region_source_failed` | 讀不到 region 資料 |
| `io_error` | 檔案讀寫失敗 |
| `timeout` | 元件自己等待的工作逾時 |
| `aborted` | 被 `abort`、`close` 或 `quit` 中斷 |
| `internal` | 其他未預期的錯誤 |
