# 原版機制差異測試

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

同樣的機關在原版 Paper、原版 Folia 與 LightCone 上各跑一次，逐 tick 比對。要回答的問題是：把世界切成多個區域同時計算，會不會改變原版機制。

標準答案（`expected/`）是 Paper 26.3 實際跑出來的結果，至少三次完全一致才會寫入。情境內容見 [SCENARIOS.md](SCENARIOS.zh-TW.md)。

## 使用方式

需要 JDK 25、Python 3.12 以上，以及一個已經準備好的測試伺服器資料夾。伺服器設定必須和產生標準答案時相同：超平坦世界、`gamemode=creative`、`online-mode=false`、`view-distance=7`、`simulation-distance=4`、`difficulty=normal`，其餘用預設值。

```
# 編譯。classpath 是 Paper API 與相依套件，可以給 jar 或整個 libraries 資料夾
python run.py build --classpath <伺服器>/libraries --jdk <JDK> --output <輸出>/LightConeMechanics.jar

# 執行並比對。launch 是啟動伺服器、讓 30 名模擬玩家連入，等主控台出現「全部情境結束」後正常關閉的指令，約需 2 分鐘
python run.py run --server <伺服器> --jar <輸出>/LightConeMechanics.jar --fresh-world --launch "<指令>"

# 只比對既有的結果
python run.py compare <伺服器>/plugins/LightConeMechanics/out
```

- 模擬玩家可以用 `benchmark/loadgen`，移動方式選 `stand`。玩家只要能登入並接受傳送即可，位置由外掛安排。
- `--fresh-world` 會刪除伺服器資料夾內的 `world*`。只能用在專門測試的資料夾。
- `--only <開頭>` 只跑部分情境。
- 同一份外掛也能在 Folia 上跑。只有 LightCone 才有的差異才是 LightCone 造成的；Folia 也有的是分區執行原本的限制。
- 結束代碼 0 代表全部相同，1 代表有差異或有情境沒跑完。

更新標準答案：在 Paper 上用 `run --no-compare --save <資料夾>` 跑三次以上，再執行 `python run.py accept <資料夾> <資料夾> <資料夾>`。任何一處不一致都不會寫入。

## 紀錄格式

每個情境一個檔案，只記錄有變化的內容：

```
# scene repeater_clock EXACT
0 b[5,0,5] redstone_wire[east=side,north=none,power=0,south=side,west=none]
2 b[5,0,4] redstone_block
= 名稱 值          最後的結果，不比對時間
# note 說明        不比對，例如分合次數與平均耗時
# fail 原因        外掛自己發現的錯誤，例如物品總數改變、機關沒有動作
# end 200          最後一個 tick。沒有這行代表沒跑完
```

每行依序是 tick、名稱、值。比對程式會指出第一個不同的 tick，以及那個 tick 內不同的內容。

## 怎麼讀結果

最後一行是各類別的通過數與總數，全部相同時是：

```
EXACT 通過 62/62；LOAD_EDGE 通過 3/3；OUTCOME 通過 8/8；REGION 通過 112/112；STAT 通過 5/5
```

- `不同  <情境>：第一個不同在第 N 個 tick`：左邊是標準答案，右邊是這次的結果。`（沒有變化）` 表示那個 tick 沒有紀錄。
- `沒有紀錄`：情境沒跑完或沒有執行，一律算失敗。
- `機關沒有動作`：變化次數低於情境要求，一律算失敗。
- `region.clock.*` 後面的分合次數必須大於 0，REGION 的結果才有意義。Paper 不分區，次數固定是 0。

## 有亂數的情境

每個區域使用自己的亂數序列，不可能逐步相同，所以只比對平均值。界線是 4.5 個標準差，標準差同時計入標準答案本身的抽樣誤差：

| 情境 | 標準差的依據 |
| --- | --- |
| `drops` | 二項分布，每種方塊 20,000 次 |
| `crops` | 每株的階段數是獨立的成長次數，變異數不超過平均值；每塊田 160 株 |
| `spawner` | 每次最多一起生成 4 隻，所以變異數不超過平均值的 4 倍 |
| `natural_spawn` | 前後時間互相影響，沒有簡單的理論值。取 35% 與實測標準差界線中較大的，只能抓到明顯的差異 |

## 已知的差異

以下是原版 Folia 上會出現的差異，屬於分區執行原本的限制。LightCone 必須全部通過；如果 LightCone 出現這些差異，代表執行順序或週期時間的修正失效：

| 情境 | 差異 | 原因 |
| --- | --- | --- |
| `sculk`、`sculk_calibrated` | 晚 1 個 tick 觸發 | 選取振動時讀的是整個世界的時間，由另一個執行緒推進，和所在區域不同步 |
| `region.daylight_phase` | 合併後每 20 個 tick 更新的時間點改變 | 更新時間點依區域的時間計算，合併後改用另一個區域的時間 |
| `region.entity_order`、`region.tnt` | 同一個 tick 內實體的執行順序改變 | 分割時依「所有實體」清單重建執行清單，兩份清單的順序可能不同 |

後兩列取決於分合發生的時機，每次執行失敗的地塊可能不同，`region.tnt` 也可能整輪都沒有出現。

`portals.edge` 在 Folia 的 6 次執行中有 1 次多出一個物品（八組物品都已抵達）。那是地獄自然掉落的緋紅蕈根（`crimson_roots`），和傳送無關。

## 確認測試抓得到錯誤

`run --sabotage <情境>=<方式>` 會故意弄壞指定的情境，比對必須失敗：

| 方式 | 效果 |
| --- | --- |
| `late` | 之後的動作晚一個 tick |
| `idle` | 不執行任何動作 |
| `dup`、`lose` | 多一個或少一個物品 |
| `nudge` | 第一個實體的速度加上百萬分之一 |
| `skip` | 中途漏記一個 tick，等同機關多跑一次 |
| `stop` | 永遠不結束 |
