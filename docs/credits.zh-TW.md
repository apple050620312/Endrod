# 來源與致謝

[<kbd>English</kbd>](credits.md) <kbd><b>繁體中文</b></kbd>

這一頁列出這個專案的想法、程式碼與參考資料各從哪裡來。

## 1. 想法：廢土貓大（LogoCat）

廢土貓大（LogoCat）是 Endrod 的作者，為台灣的 Minecraft 伺服器「廢土」打造了這個多核心平台。這個專案的目標和大部分核心想法，都來自貓大公開的內容，名稱也取自其中的「時空光錐」。

- 這裡是只根據公開資料獨立重做的版本。
- 沒有使用 Endrod 的程式碼。就我們所知，那份程式碼沒有公開。
- 和廢土貓大、廢土伺服器沒有合作關係，對方也沒有替這個專案背書。這裡的錯誤由我們負責。

「光錐」是借自物理的名詞。沒有東西比光快，所以一個事件只能影響自己光錐內的東西。可以看維基百科的[光錐](https://zh.wikipedia.org/zh-tw/%E5%85%89%E9%8C%90)。

### 貓大的回覆

2026 年 12 月，我們在 Discord 向貓大問起 Endrod 的想法與公開的技術細節（8）。貓大說，直接拿影片當提示詞交給 AI，「當然可以」做得出來，也提醒了幾件事：

- **責任**：不建議託管業者提供這種平台。提供了就有責任，有人的地圖不見時會很麻煩。
- **需求**：大部分伺服器沒有那麼多人玩，用不到多核心。真的有運算需求才值得，例如破百人。
- **外掛平行**：要平行又能直接使用 Paper 外掛，得在第一次啟動時展開所有外掛的所有情境，用類似編譯器的東西分析功能之間的因果。貓大的外掛是固定的，只要做一次；一般使用者隨意拿外掛來裝，這件事就沒辦法收斂。
- **分析的成本**：貓大印象中全速要跑 3 分鐘，有些專案後來可以到 40 秒，並註明數字可能有誤。展開的過程存在硬碟，避免吃光記憶體。
- **安全**：知道分析怎麼運作的人，可以故意寫一個讓它卡死、檔案一直變大的外掛，所以要放在沙盒裡。

### 哪個想法變成了什麼

第二欄的編號對應下面的資料清單。

| 廢土貓大的想法 | 出處 | 這個專案怎麼做 |
| --- | --- | --- |
| 以 Folia 為底，加一層相容層，讓沒改過的 Paper 外掛也能執行 | 4、5 | 目標與基底相同，已經可以載入一般外掛，還有差異要修正。見[設計第 8 節](design.zh-TW.md#8-外掛相容層) |
| 啟動時拆解外掛，安全的部分平行執行，其餘排隊 | 4、8 | 目前只採用排隊。我們測試時，靜態分析沒辦法證明 849 個事件處理函式中的任何一個是安全的，所以不會自動平行。之後會再實驗，見[計畫的階段 3](plan.zh-TW.md#階段-3放寬與長期驗證) |
| 「時空光錐」：盡量縮小玩家影響的範圍，互不影響的區域就各跑各的 | 4、6 | 目標相同，規則不同。我們看的是完整載入的區塊加上固定緩衝，不看物體的速度，因為物體可能在同一個 tick 內才加速。見[設計第 4 節](design.zh-TW.md#4-區域切分)。大小可變的做法列在[計畫的階段 3](plan.zh-TW.md#階段-3放寬與長期驗證) |
| 把單一區域內的怪物運算分給多顆核心，最後依序彙整，讓機關的結果可以重現 | 2、5 | 實體追蹤與部分尋路是這樣做：其他執行緒只讀取，由區域執行緒依原版順序套用結果。索敵只省掉重複的計算，分給多顆核心的版本量過沒有變快，所以沒有採用。見[設計第 6 節](design.zh-TW.md#6-單一區域內的平行) |
| 直接呼叫作業系統，把最繁重的區塊群體指定給不同 CPU | 6 | 還沒有做。我們測試時，核心上有其他工作的話綁定反而更慢，所以設計上是選配，而且只支援 Linux。見[設計第 7 節](design.zh-TW.md#7-排程) |
| 有人讀取時才解析容器的內容 | 1、7 | 箱子、木桶與界伏盒的物品先壓縮保留，第一次有人用到才解析。見[設計第 9 節](design.zh-TW.md#9-記憶體) |
| 不要替每位玩家的每個配方進度都建立進度物件 | 3、7 | 觸發條件由所有玩家共用一份，沒有顯示資訊的進度用到時才建立，存檔與授予的順序不變。見[設計第 9 節](design.zh-TW.md#9-記憶體) |
| 載入失敗的區塊不可以蓋掉硬碟上的好資料 | 7 | 問題與事故紀錄來自 ChunkGuardAgent，做法不同：ChunkGuardAgent 從要存的內容反推，我們在載入失敗的當下做記號，之後不寫回；改寫區域檔的標頭之前也先備份。實體、世界共用資料與玩家資料比照處理 |
| 用體感 TPS（所有玩家的平均）、最差區域 TPS、低於 15 TPS 的玩家比例來評斷伺服器 | 6 | 這就是我們的主要指標。見 [METRICS.zh-TW.md](../benchmark/contract/METRICS.zh-TW.md) |

### 貓大公開的資料

| 編號 | 資料 | 日期 |
| --- | --- | --- |
| 1 | 影片[我的老天 ... Minecraft「讀取一個方塊」呼叫了200層函數 ...](https://www.youtube.com/watch?v=eZEZo0sE1L4)，談需要時才解析容器 | 2026-06-24 |
| 2 | 影片[賣3億份 ... 擺爛3億份的 ... 超棒單核心遊戲](https://www.youtube.com/watch?v=-PRQorq73lg)，談 Paper、Folia 與單一區域分給多顆核心 | 2026-07-03 |
| 3 | 影片[記憶體超貴 ... 然而 ... 麥塊不在乎](https://www.youtube.com/watch?v=Yq11o3csuhU)，談配方進度占用的記憶體 | 2026-07-13 |
| 4 | 影片[賣3億份 ... 卻用古典物理框架 ... 那可不行](https://www.youtube.com/watch?v=cxt_CNjBGo4)，談外掛轉換與時空光錐 | 2026-11-17 |
| 5 | [介紹 EndRod 的社群貼文](https://www.youtube.com/post/Ugkx5_-AS-NKZ1NXV27XquhRrVip4P7PAtr-) | 約 2026 年 7 月 |
| 6 | 給廢土社群的 Endrod 公告，附伺服器指標圖 | 約 2026 年 11 月 |
| 7 | [GitHub 帳號 kuohsuanlo](https://github.com/kuohsuanlo)：[LazyContainerAgent](https://github.com/kuohsuanlo/LazyContainerAgent)、[BetterRecipeMemory-Datapack](https://github.com/kuohsuanlo/BetterRecipeMemory-Datapack)、[ChunkGuardAgent](https://github.com/kuohsuanlo/ChunkGuardAgent)、[PlaceRevertDropFix](https://github.com/kuohsuanlo/PlaceRevertDropFix) | 2026 |
| 8 | 在 Discord 回覆我們的提問 | 2026 年 12 月 |

影片與貼文都在 [廢土貓大 LogoCat](https://www.youtube.com/@LogoCat) 頻道。伺服器網站是 [mcfallout.net](https://www.mcfallout.net/)。

我們閱讀這些 repository 時，只有 PlaceRevertDropFix 標示了授權（MIT）。全部都只閱讀理解想法，沒有複製程式碼。這個 repository 也不包含任何影片、貼文、圖表或逐字稿。

## 2. 建立在哪些程式碼之上

| 專案 | 用途 | 授權 |
| --- | --- | --- |
| [Folia](https://github.com/PaperMC/Folia) | 伺服器的基底：區域與區域排程 | GPL-3.0 |
| [Paper](https://github.com/PaperMC/Paper) | Folia 的上游，以及外掛 API | GPL-3.0，部分為 MIT |
| [Moonrise](https://github.com/Tuinity/Moonrise)、[ConcurrentUtil](https://github.com/Spottedleaf/ConcurrentUtil) | Paper 與 Folia 內的區塊系統與並行資料結構 | GPL-3.0 |
| [Canvas](https://github.com/CraftCanvasMC/Canvas) | `io.canvasmc.canvas` 的外掛 API 類別，以及 `Server`、`World`、`OfflinePlayer` 對應的方法。伺服器端的實作是自己寫的 | GPL-3.0 |
| Spigot、CraftBukkit、Bukkit | Paper 的上游 | 見 Paper repository 的授權說明 |

建置使用 Gradle 與 [paperweight](https://github.com/PaperMC/paperweight)。測試與量測工具使用 JUnit、Gson 與 `jsonschema`。

Minecraft 屬於 Mojang 與 Microsoft。這個 repository 沒有任何完整的 Minecraft 原始碼檔案，只有 patch 必須附上的前後幾行。

## 3. 比較過的專案

閱讀這些專案是為了比較做法，沒有取用它們的程式碼。

- [Canvas](https://github.com/CraftCanvasMC/Canvas) 的伺服器端，也是 benchmark 的比較對象之一。它的外掛 API 列在第 2 節。`network.filter-velocity` 哪些實體仍要送出速度，是照它的清單；`travel.loading-screen` 是照它的做法。
- [Purpur](https://github.com/PurpurMC/Purpur)：`network.lenient-keepalive` 的判斷方式來自它的 alternative keepalive。
- [ShreddedPaper](https://github.com/MultiPaper/ShreddedPaper)、[Luminol](https://github.com/Luminol-Custom-Archived/Luminol)、[Leaf](https://github.com/Winds-Studio/Leaf)。
- [Async](https://github.com/AxalotLDev/Async)、[C2ME](https://github.com/RelativityMC/C2ME-fabric)、[MCMTFabric](https://github.com/himekifee/MCMTFabric)、[JMT-MCMT](https://github.com/jediminer543/JMT-MCMT)、[DimensionalThreading](https://github.com/WearBlackAllDay/DimensionalThreading)。

## 4. 論文與技術文件

選擇設計時讀過的資料。

**平行世界與順序**

- [Behavioral Simulations in MapReduce](https://arxiv.org/abs/1005.3773)（2010）
- [Scalability for Virtual Worlds](https://typeset.io/pdf/scalability-for-virtual-worlds-1kty6ebvet.pdf)（2009）
- [Internally deterministic parallel algorithms can be fast](https://jshun.csail.mit.edu/determ.pdf)（2012）
- [Block-STM: Scaling Blockchain Execution by Turning Ordering Curse to a Performance Blessing](https://arxiv.org/abs/2203.06871)（2022）
- [AI Metropolis: Scaling Large Language Model-based Multi-Agent Simulation with Out-of-order Execution](https://arxiv.org/abs/2411.03519)（2024）
- [An efficient synchronization mechanism for mirrored game architectures](https://www.eecg.utoronto.ca/~ashvin/courses/ece1746/2003/reading/cronin-netgames02.pdf)（2002）
- Box2D：[Simulation Islands](https://box2d.org/posts/2023/10/simulation-islands/)、[Determinism](https://box2d.org/posts/2024/08/determinism/)

**量測 Minecraft 伺服器**

- [Meterstick: Benchmarking Performance Variability in Cloud and Self-hosted Minecraft-like Games](https://arxiv.org/abs/2112.06963)（2021）

**外掛分析與鎖**

- [Tai-e: A Static Analysis Framework for Java by Harnessing the Best Designs of Classics](https://arxiv.org/abs/2208.00337)（2022）
- [Taming reflection](https://bodden.de/?p=968)（2011）
- [Inferring locks for atomic sections](https://www.microsoft.com/en-us/research/wp-content/uploads/2016/12/pldi08_li.pdf)（2008）

**執行緒與 CPU 核心**

- [Exploring multi-threaded Java application performance on multicore hardware](https://soft.vub.ac.be/~jsartor/researchDocs/OOPSLA2012multicore-camera.pdf)（2012）
- [Characterizing and optimizing hotspot parallel garbage collection on multicore systems](https://ranger.uta.edu/~jrao/papers/EuroSys18.pdf)（2018）
- LMAX：[Reducing system jitter](https://technology.lmax.com/posts/reducing-system-jitter/)
- Linux：[sched(7)](https://man7.org/linux/man-pages/man7/sched.7.html)、[CPU isolation](https://docs.kernel.org/admin-guide/cpu-isolation.html)、[cgroup v2](https://docs.kernel.org/admin-guide/cgroup-v2.html)
- Windows：[CPU Sets](https://learn.microsoft.com/windows/win32/procthread/cpu-sets)

**伺服器文件**

- Folia：[region logic](https://docs.papermc.io/folia/reference/region-logic)、[overview](https://docs.papermc.io/folia/reference/overview)、[FAQ](https://docs.papermc.io/folia/faq/)
- Canvas：[affinity scheduler](https://docs.canvasmc.io/canvas/scheduler/affinity)

## 5. 有遺漏或寫錯？

如果有想法或來源漏掉、寫錯，請開 issue 告訴我們，我們會更正。
