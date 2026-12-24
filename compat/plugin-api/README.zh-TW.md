# 外掛相容性差異測試

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

同一組外掛 jar 在 Paper 與 LightCone 上各跑一次，逐項比對結果。外掛用一般 Paper 外掛的寫法：沒有標示支援區域執行緒，也不使用區域排程器。

標準答案是 Paper 26.3 的實際結果，不是 LightCone 目前做得到的程度。LightCone 做不到的項目就應該失敗。

## 內容

| 路徑 | 說明 |
| --- | --- |
| `run.py` | 編譯、執行、比對、產生標準答案與說明文件 |
| `test_run.py` | 比對程式自己的測試，不需要伺服器 |
| `SCENARIOS.md` | 每個情境的說明，由 `run.py docs` 產生 |
| `expected/paper-26.3.json` | Paper 的標準答案 |
| `plugin/suite/` | 測試外掛，情境依分類寫在 `*Cases.java` |
| `plugin/helper/` | 第二個外掛，提供共用服務 |
| `plugin/victim/` | 測試中會被停用、重新啟用或執行期載入的外掛，同一份程式碼做成三個 jar |

## 執行

需要 Python 3.10 以上、JDK 25、`paper-api` 26.3 的 jar，以及它相依的函式庫（指向 Gradle 快取即可）。不需要 Gradle。

```text
python run.py build --api <paper-api.jar> --libs <函式庫所在資料夾> --javac <javac>
python run.py run --server <伺服器資料夾> --label lightcone --seconds 420 -- <啟動指令>
python run.py compare build/results/lightcone-1.jsonl
```

`--` 之後的啟動指令負責啟動伺服器、讓模擬玩家加入，結束後正常關閉伺服器。`run.py` 會取代這些參數：

| 參數 | 內容 |
| --- | --- |
| `{server}` | 伺服器資料夾 |
| `{bots}` | 模擬玩家數，固定 16 |
| `{seconds}` | 模擬玩家停留的秒數。太短會讓後面的情境變成「沒跑到」 |
| `{command}` | 要從主控台標準輸入送出的指令，`cmd.console-stdin` 靠它判定 |

啟動指令要符合的條件：

- 模擬玩家名稱是 `b0000` 到 `b0015`，會確認傳送、回應 keep-alive、每 50 毫秒送一次位置，血量歸零時要求重生。站著不動即可。
- 先讓模擬玩家離線，再停止伺服器。`life.quit-event` 靠這個順序判定。
- 伺服器是預設的超平坦世界，草地在 Y = -61，要允許地獄。設定值以離線模式、創造模式、視距 7、模擬距離 4 為準。

**`run` 會刪除伺服器資料夾內的 `world`、`world_nether`、`world_the_end`、`compat_*` 與測試外掛的資料夾**，每次都從新的世界開始。請使用專用的伺服器資料夾。EULA 由使用者自己處理，這裡的程式不會碰。

全部情境在 Paper 上約需四分鐘。要縮短單次執行時間，可以用 `--only` 分批，再合成一份：

```text
python run.py run --label a --only "^(sched|event|life)" ...
python run.py run --label b --only "^(shared|lock|cmd)" ...
python run.py run --label c --only "^(cross|tp|api)" ...
python run.py merge build/results/a-1.jsonl build/results/b-1.jsonl build/results/c-1.jsonl --out build/results/lightcone-1.jsonl
```

少跑一批，或任何一批沒有跑到最後，合併後的結果都不會通過。電腦忙的時候，建立世界這類情境會慢好幾倍，出現「沒跑到」而且伺服器沒有異常時，先把 `--seconds` 加長再跑一次。

## 判定

| 分類 | 意思 |
| --- | --- |
| 相同 | 所有值都和標準答案相同，所有條件都成立 |
| 不同 | 有值不同、缺少、多出，或條件不成立 |
| 例外 | 情境丟出例外 |
| 逾時 | 情境在時間上限內沒有完成 |
| 沒跑到 | 沒有結果。開始後伺服器停止也算在這裡 |

只有全部相同、外掛執行到最後、情境版本和標準答案一致，結束代碼才是 0。用 `--only` 比對部分情境時，全部相同也只會回傳 3。

每個情境輸出三種資料：

- `values`：必須完全相同。
- `invariants`：本來就不固定，只檢查條件，例如「事件次數夠多」。條件的數量與名稱也要和標準答案相同。
- `info`：只供人閱讀，例如事件總數、用了幾條執行緒、第一個錯誤的內容。

## 怎麼製造多區域的情況

- 十六位模擬玩家分散在八個地點，相鄰地點距離四千格。
- 每個地點有十二組偵測器時鐘，不停觸發 `BlockRedstoneEvent`。「在事件內」的情境都在這種由方塊 tick 觸發的事件裡執行，不是由外掛自己觸發。
- 並行情境讓八個地點的事件執行同一段沒有同步的程式碼，每次 400 到 3000 個事件以上，讀取與寫入之間刻意停留一小段時間。
- 模擬玩家站著不動也要有真正的 `PlayerMoveEvent`：伺服器先轉動玩家，再用不影響角度的方式同步位置。用戶端不知道自己被轉過，下一個封包帶著原本的角度，伺服器就判定玩家轉身。布置時依序嘗試原版 `tp` 指令、相對傳送旗標、上下坐騎，採用第一個有效而且玩家沒有偏離原位的方法，寫在結果檔 `setup` 那一行的 `nudge`。這樣 `tp` 指令不能用時，移動事件的情境仍然測得到。

布置環境時若同步 `teleport()` 不支援，會改用 `teleportAsync()`，讓其他情境仍有機會執行。同步傳送本身由 `tp.*` 判定。

並行情境中途丟例外時，`errors` 會列出例外類別，`info.failed` 是失敗次數，`info.first_error` 是第一個例外的內容與堆疊。`lost` 只計算沒有丟例外卻遺失的資料。物品守恆的情境另外用 `info.removed_before_exception` 記錄「已經從來源拿走，放進目的地時丟例外」的數量，可以分辨損失是例外造成的，還是沒有任何錯誤就不見。

`info.threads` 是並行情境實際用到的執行緒數。在有區域的伺服器上，如果全部都是 1，代表沒有真的平行，通過也不算數。

## 確認並行情境抓得到錯誤

`run --chaos` 會故意把事件內容丟給八條執行緒同時執行，模擬完全沒有排隊的伺服器。這時 `shared.*` 應該失敗；沒有失敗的情境就沒有鑑別力。`lock.*` 有一部分自己加了真正的鎖或不需要排隊，本來就會通過，它們檢查的是會不會卡死。`compare` 不會把這種結果當成通過。

## 更新標準答案

改過 `plugin/` 內任何檔案後，舊的標準答案就不能再用：

```text
python run.py run --server <Paper 伺服器資料夾> --label paper --runs 3 --seconds 420 -- <啟動指令>
python run.py golden build/results/paper-1.jsonl build/results/paper-2.jsonl build/results/paper-3.jsonl
python run.py docs
```

`golden` 要求三次以上的完整執行、結果完全一致、沒有例外或逾時、條件全部成立，否則不寫出檔案。不要手動修改標準答案。

## 新增情境

在對應的 `*Cases.java` 用 `c.add(代號, 說明, 內容)` 註冊。情境在測試自己的執行緒上執行：

- `t.main(...)`：在 `runTask` 的同步工作內執行。
- `t.inEvent(地點, ...)`：在該地點的紅石事件內執行。
- `t.inMove(玩家, ...)`：在玩家的移動事件內執行。
- `Storm.run(...)`：讓八個地點同時執行。

實體編號、時間、執行緒名稱這類不固定的值不要放進 `put`；改用 `inv` 檢查條件，或用 `info` 記錄。

接著在 `scenarios.en.json` 補上這個代號的英文說明，再執行 `run.py docs` 重新產生兩種語言的清單。

## 沒有涵蓋

- 玩家互動封包：點擊物品欄、放置方塊、攻擊、使用物品。模擬玩家不會送這些封包。
- 直接使用伺服器內部類別、反射或封包函式庫的外掛。
- 真正的第三方外掛。這裡全部是自己寫的測試外掛，通過不代表市面上的外掛都能用。
- 長時間執行，以及大量玩家同時在線上。並行情境刻意製造最密集的衝突，失敗的比例不代表一般伺服器會遇到的頻率。
- `reload` 指令、資料包函式、其他外掛的非同步資料庫連線。
