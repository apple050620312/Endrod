# Endrod

多核心 Minecraft 伺服器平台。目標是讓單一伺服器的負載分散到所有 CPU 核心，並縮小高負載區域對其他玩家的影響。

以 [Folia](https://github.com/PaperMC/Folia) 26.3 為基底，修改以 patch 形式保存。

目前在開發階段，**不要用在正式環境，也不要拿重要的存檔來測試**。

## 目前可以做到

- 建置、啟動、連線與正常關閉。
- `/endrod` 顯示全伺服器 TPS 與每位玩家實際得到的 TPS。
- 預設用四分之三的處理器執行區域。

設定檔 `config/endrod.yml` 的 `regions`、`plugins`、`parallel` 已經可以讀取，但對應的功能還在開發，目前改了沒有效果。

## 目標

- 依區域平行運算，充分使用多核心。
- 縮小玩家活動的影響範圍，避免高負載區域拖慢鄰近玩家。
- 沒有標示支援區域執行緒的 Paper 外掛也能執行。
- 每項功能都能單獨關閉，關閉後的行為和 Folia 相同。
- 用可重現的 benchmark 衡量每項改動。

設計內容見 [docs/design.md](docs/design.md)，開發順序見 [docs/plan.md](docs/plan.md)。

## 衡量指標

| 指標 | 定義 |
| --- | --- |
| 玩家 TPS | 每位玩家所在區域的 TPS 加總，除以玩家數 |
| 最差區域 TPS | 所有區域中最低的 TPS |
| 卡頓玩家比例 | 所在區域 TPS 低於 15 的玩家比例 |

## 建置

需要 Git 與 JDK 21 以上；編譯用的 JDK 25 會自動下載。

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

執行檔會放在 `endrod-server/build/libs/`。Windows 要先執行 `git config --global core.longpaths true`。

第一次啟動伺服器前，需要自行閱讀並同意 [Minecraft EULA](https://aka.ms/MinecraftEULA)。

## 資料夾

| 路徑 | 內容 |
| --- | --- |
| `endrod-server/` | 伺服器程式與 patch |
| `endrod-api/` | API 與 patch |
| `benchmark/` | 量測工具與情境 |
| `docs/` | 設計與開發計畫 |

## 授權

伺服器程式沿用 Folia 的 [GPL-3.0](LICENSE)。Paper 與 Folia 各檔案保留原本的著作權聲明。
