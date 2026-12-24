# LightCone benchmark 契約

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

這個資料夾定義 benchmark 各元件之間的檔案格式、指令與指標公式。各元件只透過這裡定義的檔案、console 指令與 stdin／stdout 溝通，不呼叫彼此的程式碼。

目前版本：`schemaVersion` 1，四個情境的 `version` 都是 1。

## 先讀哪一份

| 你要做的元件 | 必讀 |
| --- | --- |
| 情境外掛 `bench-scenario` | [PROTOCOL.md](PROTOCOL.zh-TW.md)、[SCENARIOS.md](SCENARIOS.zh-TW.md) |
| 指標外掛 `bench-metrics` | [PROTOCOL.md](PROTOCOL.zh-TW.md)、[METRICS.md](METRICS.zh-TW.md) 第 1～2 節 |
| 負載產生器 `loadgen` | [PROTOCOL.md](PROTOCOL.zh-TW.md) |
| 執行腳本 runner | [PROTOCOL.md](PROTOCOL.zh-TW.md)、[SCENARIOS.md](SCENARIOS.zh-TW.md)、[METRICS.md](METRICS.zh-TW.md) 第 7 節 |
| 報表工具 | [METRICS.md](METRICS.zh-TW.md)、`metrics-cases/` |
| 正確性檢查 verifier | [SCENARIOS.md](SCENARIOS.zh-TW.md) 的 S3 與 S8、[METRICS.md](METRICS.zh-TW.md) 第 6 節 |

文件與 schema 不一致時，格式以 schema 為準，公式以 `METRICS.md` 為準；發現不一致就是契約的錯誤，要修契約，不要各自解讀。

## 名詞

- **run**：伺服器啟動一次到停止。統計時一個 run 算一個樣本。
- **step**：run 裡的一級負載或一個距離。每個 step 有自己的安定期與量測時段。
- **bucket（格）**：量測時段切成的 5 秒小段，每個 step 從 0 起算。
- **arm**：被比較的一個版本，以 `A`、`B` 等代號表示。
- **pair（對）**：每個 arm 各跑一次、時間相鄰的一組 run。
- **region**：伺服器平行運算的單位。沒有 region 的伺服器視為只有一個，id 固定是 `server`。

## 檔案

| 路徑 | 內容 |
| --- | --- |
| `schemas/*.schema.json` | JSON Schema，draft 2020-12。`common` 放共用定義 |
| `protocol/state-machine.json` | 機器可讀的狀態機與逾時 |
| `scenarios/<id>.default.json` | 各情境的預設參數，主要設定是視距 7、模擬距離 4 |
| `examples/<schema>/` | `valid-*.json` 必須接受，`invalid-*.json` 必須拒絕 |
| `examples/invalid-expectations.json` | 每份錯誤範例應該在哪個位置、因為哪個關鍵字失敗 |
| `examples/transcripts/` | 完整的控制訊息往來，包含正常、建立世界、中止與錯誤的例子 |
| `examples/run-dir/` | 一次小型 S3 測試的完整輸出，各檔案彼此一致。數字是人造的 |
| `examples/server-log.txt` | 從伺服器 log 擷取 `BENCH` 事件的例子 |
| `metrics-cases/` | 手算的輸入與期望輸出，說明在 [METRICS.md](METRICS.zh-TW.md) 第 8 節 |
| `contract_checks.py` | schema 表達不了的跨欄位規則（錯誤代碼 `C01`～`C36`） |
| `reference_metrics.py` | 指標公式的參考實作，只用來核對手算案例。報表工具要自行實作 |

## 一次比較的輸出目錄

```text
<comparisonId>/
  comparison.json        runner       開始前寫入，每個 run 結束後更新 runs[].status
  runs/<runId>/
    scenario.json        runner       啟動伺服器前寫入，外掛從這裡讀參數
    run.json             runner       伺服器停止後寫入；不論成功、無效或失敗都要寫
    players.ndjson       bench-metrics
    regions.ndjson       bench-metrics
    rigs.ndjson          bench-scenario   只有 S3、S8
    manifest.json        bench-scenario   只有 S8
    loadgen.ndjson       loadgen
    os.ndjson            runner       每秒一行，從伺服器 ready 到停止
    control.ndjson       runner       收發的每則控制訊息
    correctness.json     verifier     只有 S3、S8
    summary.json         報表工具
    runner.log           runner       中止的原因；只有 loadgen 提早結束的那一行有固定格式，見 PROTOCOL.md 第 7 節
    gc.log、recording.jfr、server.log、config/   原始資料，格式不在契約內
```

`scenario.json` 是「已解析」的情境檔：`params` 已經套用這一對的 variant，`variants` 固定是 `[{}]`，其餘照原檔。`steps` 保持原順序；實際順序由 `step` 指令的 `scenarioStep` 決定。

共同規則：

- UTF-8、沒有 BOM、換行用 LF。NDJSON 每行一個 JSON，最後一行也要有換行。
- 不允許 `NaN`、`Infinity`。沒有資料就填 `null`，不可以填 0 或 20 代替。
- 所有物件都不接受未定義的欄位。
- `*.json` 先寫暫存檔再改名，讀的人不會看到寫一半的檔案。
- `failed` 的 run 可能留下被截斷的最後一行，只有這種情況可以略過該行。`--run-dir` 仍會回報它。
- 不記錄電腦名稱、使用者名稱與使用者目錄。`jvm.args` 裡的本機路徑要換成 `<HOME>` 或 `<RUN_DIR>`。

## 時間

- `t0UnixMs` 是 runner 在啟動伺服器前決定的 Unix 毫秒時間，傳給每個元件，並等於 `run.json` 的 `startedAtUtc`。
- 所有 `t` 都是相對於 `t0UnixMs` 的整數毫秒。
- 每個元件啟動時用系統時鐘算一次差值，之後只用單調時鐘（例如 `System.nanoTime()`）往前推，避免系統校時造成跳動。

## 開跑前的檢查

runner 在啟動伺服器前檢查下列項目，任何一項不符合就不執行，並印出原因：

- 情境檔符合 schema 與跨欄位規則 `C01`～`C07`。每個 variant 都要套用後再檢查，訊息會寫出是哪一條規則。
- 每個 arm 的 `server.properties` 符合要求（監聽位址、線上模式、壓縮、世界類型、視距與模擬距離等）。Paper、Folia、Canvas 與 LightCone 都要設定 `sync-chunk-writes=false`，並在 `paper-global.yml` 把 `spark.enabled` 設為 `false`。
- region tick 執行緒數與 `tickThreads` 相同。

[SCENARIOS.md](SCENARIOS.zh-TW.md) 第 1 節的其他設定（漏斗、activation range、碰撞、延遲卸載）runner 不檢查，要自己確認每個 arm 相同。

## 執行測試

需要 Python 3.12 以上與 `jsonschema`。在專案根目錄執行：

```text
uv pip install --python .venv/Scripts/python.exe jsonschema
.venv/Scripts/python.exe benchmark/contract/validate.py
```

檢查自己元件的輸出：

```text
.venv/Scripts/python.exe benchmark/contract/validate.py --run-dir <run 目錄>
.venv/Scripts/python.exe benchmark/contract/validate.py --scenario <情境檔>
.venv/Scripts/python.exe benchmark/contract/validate.py --comparison <comparison.json>
```

通過時結束代碼是 0，有問題是 1。其他語言的元件可以直接用 `examples/` 與 `metrics-cases/` 當測試資料。schema 的 `$id` 使用不存在的網域 `lightcone.invalid`，驗證器要從 `schemas/` 載入，不要連網。

## 版本規則

契約凍結後：

| 變動 | 要做的事 |
| --- | --- |
| 新增、移除、改名欄位，改變型別、單位、enum 或意義 | `schemaVersion` 加 1 |
| 改變指令、事件、狀態機或逾時 | `schemaVersion` 加 1 |
| 改變指標公式或合格條件 | `schemaVersion` 加 1 |
| 改變情境的布置、參數預設值、steps、安定或量測時間 | 該情境的 `version` 加 1 |
| 啟用保留的情境（`S1a`、`S3b`、`S4`～`S7`） | `schemaVersion` 加 1，新情境從 `version` 1 開始 |
| 只改文字說明，或增加不改變規則的範例 | 不用改版本 |

- `schemaVersion` 或 `scenario.version` 不同的結果不可以放在一起比較。
- 用命令列臨時改參數也算不同情境：`scenario.params` 不同的 run 不可以合併。
- 每次變動都要同時更新 schema、文件、範例與測試。

## 設計取捨

| 決定 | 理由 |
| --- | --- |
| run 裡再分 step，`summary.json` 依 step 記錄 | 負載階梯與距離階梯都在同一次啟動內完成，一個 run 只有一組指標放不下 |
| `t` 與量測時段由 runner 統一指定 | 外掛、loadgen 與系統取樣是不同程序，各自起算就無法對齊同一格 |
| 兩個外掛用不同的 console 指令 | 兩個外掛不能註冊同一個指令，也不能互相呼叫 |
| 指令一律是帶 `seq` 的單一 JSON | 一種解析方式，而且能分辨回覆屬於哪個指令。長參數改放 `scenario.json` |
| `regions.ndjson` 保存每個 tick 的耗時 `msptSamples` | 各格的 P95 不能合併成整段的 P95／P99 |
| `isNew` 搭配 `isGone` 與實際 `seconds` | region 可能只存在半格，固定用 5 秒去除會得到錯誤的 TPS |
| 用 `regionsCreated`／`regionsGone`，不叫合併、分割次數 | 定時快照只看得出出現與消失。合併與分割改用玩家是否同 region 判斷 |
| S1b 用兩組玩家，分成靠近與遠離兩個方向 | 直接量到合併與分開的距離。分開的條件通常比較嚴，兩個方向的答案可能不同 |
| 生物負載用屍殼，不用殭屍；所有測試生物無敵 | 殭屍白天會燃燒，也會感染村民，實體數無法維持固定 |
| 紅石與漏斗結果存成 `rigs.ndjson`，並檢查裝置是否停住 | 裝置完全停住時計數 0、tick 0，只比對比例會誤判為正確 |
| 新增 `manifest.json`、`correctness.json` | 布置端與檢查端需要共同的清單格式 |
| 開始前檢查與量測後檢查分開，安定之後才檢查 | region 要等區塊卸載後才會穩定，太早檢查會誤判 |
| `failed` 優先於 `invalid` | 伺服器當機不能因為同時有背景負載就被當成無效而消失 |

## 還沒校正的初始值

以下數字是估計，要先用同一個版本比較自己（`aa`）與單一 bot 測試校正；改動時依版本規則處理：

- S3 的 `machineEntityCount`（目前 10000，`machineCalibrated` 為 `false`）。目標是讓機器區在基底伺服器上單獨跑約 8～10 TPS。校正前不可以執行 `full`。
- 安定條件、各種逾時與環境有效性門檻。
- S8 的合併與分割節奏，以及 `minMerges`、`minSplits`。
