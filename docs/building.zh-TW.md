# 建置

[<kbd>English</kbd>](building.md) <kbd><b>繁體中文</b></kbd>

## 準備

- 安裝 Git 與 JDK 21 以上。編譯用的 JDK 25 會自動下載。
- 建置時會用 Git 套用 patch，所以要先在 Git 設定名稱與信箱（`git config --global user.name` 與 `git config --global user.email`）。
- Windows 要先執行 `git config --global core.longpaths true`。

## 編譯

```sh
./gradlew applyAllPatches
./gradlew createPaperclipJar
```

執行檔會放在 `lightcone-server/build/libs/`。

外掛看到的版本是 `26.3.build.<編號>-alpha`，編號用環境變數 `BUILD_NUMBER` 指定，沒有指定時是 0。

第一次啟動伺服器前，需要自行閱讀並同意 [Minecraft EULA](https://aka.ms/MinecraftEULA)。

## 資料夾

| 路徑 | 內容 |
| --- | --- |
| `lightcone-server/` | 伺服器程式與 patch |
| `lightcone-api/` | API 與 patch |
| `benchmark/` | 量測工具與情境 |
| `compat/` | 和 Paper 比對行為的測試 |
| `tools/` | 開發用的工具 |
| `docs/` | 所有說明文件 |
