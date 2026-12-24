# bench-scenario

[<kbd>English</kbd>](README.md) <kbd><b>繁體中文</b></kbd>

在 Paper、Folia、Canvas 與 LightCone 26.3 上布置 S1b、S2、S3、S8 情境的外掛。四種伺服器用同一個 jar。
指令、事件與檔案格式以 [`contract/`](../contract/README.zh-TW.md) 為準。

## 建置與測試

```bash
./gradlew -p benchmark :bench-scenario:build
python benchmark/contract/validate.py --run-dir benchmark/bench-scenario/build/contract-check/S3
python benchmark/contract/validate.py --run-dir benchmark/bench-scenario/build/contract-check/S8
```

單元測試用記憶體裡的假伺服器跑完整流程，並把 S3、S8 的輸出寫到 `build/contract-check/`，再由契約的檢查程式驗證。
測試不會啟動 Minecraft，所以下面的項目要在真的伺服器上確認。

## 使用條件

- 啟動參數要有 `-Dbench.runDir`、`-Dbench.runId`、`-Dbench.t0UnixMs`，run 目錄裡要有 `scenario.json`。
- `build` 只接受空白的預設超平坦世界（草地在 y = -61）。`prepare` 之前要還原 `build` 產生的世界。
- `finish` 不移除生物與掉落物，S8 關閉伺服器後的檢查需要它們。每個 run 都從還原的世界開始，不靠外掛清理。

## 第一次在伺服器上要驗證什麼

1. 四種伺服器都能載入並送出 `ready`，`serverKind` 正確。
2. 同一份情境在四種伺服器上 `build` 出相同的 `structureSha256`，重新啟動伺服器後 `prepare` 相符。
3. 先用 Paper 跑 S3：時鐘每 20 tick 一次、漏斗每 8 tick 搬一個，`rigs_running` 全數通過。這是裝置設計第一次在真的紅石上執行。
4. 村民認得床與工作站；生物沒有穿牆或離開布置範圍。
5. S2 最大的 step 能在 300 秒內布置完 25,000 隻生物，`entity_count` 通過。
6. Folia、Canvas、LightCone 上，S2 與 S8 的 `groups_separate` 判斷正確。
7. S8 的 region 合併與分割之後，裝置計數沒有中斷；shuttle 整段時間都有物品可丟；關閉伺服器後的物品與生物檢查通過。
8. 量測期間送 `abort`，以及中途讓玩家離線，都會收到契約規定的回覆。
9. 比較有沒有啟動裝置計數時的 MSPT。外掛每 tick 讀取所有時鐘的輸出，並監聽漏斗搬運事件。
