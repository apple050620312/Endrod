# bench-metrics

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

量測用的伺服器外掛：記錄每位玩家實際得到的 tick 數，以及每個 region 每個 tick 的耗時。同一個 jar 可以裝在 Paper、Folia、Canvas 與 LightCone 26.3 上。

輸出格式與控制協定以 [`contract/`](../contract/README.zh-TW.md) 為準，本文只說明這個外掛怎麼做到。

## 建置與測試

在 `benchmark/` 執行：

```
../gradlew :bench-metrics:build         # 編譯並測試，jar 在 build/libs/
../gradlew :bench-metrics:hotPathCost   # 量測每次記錄的成本
python bench-metrics/tools/check_contract.py   # 用契約的程式檢查重播輸出，要先跑過測試
```

測試不需要伺服器：

- **契約重播**：把契約的案例還原成一連串 tick，用虛擬時鐘走完整個控制協定，量出來的資料必須和原本相同。
- **並行壓力**：4 條執行緒 tick，同時隨機換區、合併、分割、上下線，最後的總數必須和獨立計算的一致。
- **失敗路徑**：缺少內部類別、緩衝滿、檔案已存在等情況都要回報錯誤。

## 使用

由 runner 啟動伺服器並帶上 `-Dbench.runDir`、`-Dbench.runId`、`-Dbench.t0UnixMs`。缺少任何一個時外掛會停用自己。之後的指令都從 console 送出，格式是 `bench-metrics <JSON>`。

## 量測方式

| 資料 | 來源 |
| --- | --- |
| 玩家 tick 數 | 每位玩家用公開的 entity scheduler 每個 tick 執行一次。工作跟著玩家換 region，計數器不需要搬移 |
| region tick 耗時 | 公開的 `ServerTickEndEvent`。分區伺服器在每個 region 的 tick 結束時，於該 region 的執行緒上觸發 |
| region 清單、玩家數、實體數、區塊數 | 分區伺服器讀內部類別（`server/FoliaHandles`）；Paper 永遠是一個 `server`，只用公開 API |

分區伺服器的內部成員在啟動時檢查一次，缺少任何一個就送出 `region_source_failed`，不會輸出空資料。量測期間還會拿伺服器自己的 tick 計數核對事件數量，相差超過 2 個同樣視為失敗。region 結構改變時，只需要換掉 `RegionSource` 的實作。

- tick 執行緒只寫自己的計數器與環狀緩衝，不配置物件、不加鎖、不寫檔。取樣與寫檔各有一條自己的執行緒。
- 緩衝與寫檔佇列都有上限，滿了就讓量測失敗。
- 相鄰兩格共用邊界上的同一次快照，tick 不會遺失或重複。
- region 在一格的中途出現或消失時，只計入第一次與最後一次快照之間結束的 tick。沒計入的數量會寫在 log 的警告裡。
- 耗時不包含兩個 tick 之間執行的工作，例如區塊任務。
- 玩家加入後的第一個 tick 是計時起點，不算進 `ticks`。
- 只記錄名稱是 `b0000` 格式的玩家，其他人會略過並警告。

## 記錄成本

在開發機（JDK 25、Windows，同時有其他工作在跑）以 `hotPathCost` 量測，每種 8000 萬次：

| 動作 | 頻率 | 中位數 | P99 | 配置 |
| --- | --- | --- | --- | --- |
| 玩家計數（含查詢 region） | 每位玩家每個 tick 一次 | 17 ns | 172 ns | 0 bytes |
| region tick 紀錄（含查詢 region 與讀時鐘） | 每個 region 每個 tick 一次 | 37 ns | 180 ns | 0 bytes |

每個數字是連續 2 萬次的平均，中位數與 P99 取自 4000 輪。1000 位玩家時，一個 tick 合計約 17 微秒，是 50 毫秒的 0.03%。

成本只包含外掛自己的程式碼，不含伺服器呼叫排程器與事件的時間。裝與不裝外掛的差異要在伺服器上量。

## 第一次在伺服器上要驗證什麼

以下項目無法用單元測試確認：

1. 同一個 jar 在 Paper、Folia、Canvas、LightCone 上都能載入，`ready` 的 `regionSource` 分別是 `paper`、`folia`、`canvas`、`lightcone`。
2. console 收到的 JSON 沒有被改寫引號或空白，`BENCH` 行符合契約的格式。
3. 分區伺服器有多個 region 時，每個 region 都有樣本，而且沒有出現 `region_source_failed`。
4. 20 TPS 時每位玩家每格約 100 個 tick。跨越 region 邊界時總數連續，`regionChanges` 有增加。
5. 兩名玩家靠近再分開時，`isNew`、`isGone` 與實際的合併、分割相符，log 裡沒計入的 tick 只占極少數。
6. 讓一個 region 停住 10 秒：其他 region 照常輸出，停住的玩家 `ticks` 為 0、`seconds` 約 5。
7. 玩家死亡重生、換世界後繼續計數，離線後不再出現。
8. 在 LightCone 上，這個外掛以原生方式執行，沒有排隊，也沒有要求獨占。
9. 整個 run 目錄通過 `contract/validate.py --run-dir`。
10. 同一情境裝與不裝外掛，MSPT 中位數相差不到 1%。
