# 情境說明

[<kbd>English</kbd>](SCENARIOS.md) <kbd><b>繁體中文</b></kbd>

這份檔案由 `run.py docs` 產生，不要手動修改。說明文字寫在 `plugin/suite` 的情境註冊處。

「只檢查條件」列出的項目本來就不固定，比對時只要求條件成立；其餘的值必須和標準答案完全相同。

## 排程（22）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `sched.run-task-order` | 同一個 tick 內多個 runTask 依登記順序執行 |  |
| `sched.later-delays` | runTaskLater 在指定的 tick 執行，延遲 0 與 1 的差別 |  |
| `sched.timer-interval` | runTaskTimer 的首次延遲與間隔固定 |  |
| `sched.mixed-order` | 計時器與單次工作落在同一個 tick 時的先後順序 |  |
| `sched.cancel-self` | 計時器在自己的工作內取消自己：BukkitRunnable、BukkitTask、cancelTask 三種寫法 |  |
| `sched.cancel-other-same-tick` | 先執行的工作取消同一個 tick 稍後要執行的工作 |  |
| `sched.cancel-from-async` | 非同步執行緒取消同步計時器後不會再執行 | `ran_before_cancel` |
| `sched.call-sync-method` | 非同步工作用 callSyncMethod 取得主執行緒的結果，連續二十次 |  |
| `sched.call-sync-method-exception` | callSyncMethod 內的例外由 get() 以 ExecutionException 帶出 |  |
| `sched.call-sync-method-on-main` | 在主執行緒呼叫 callSyncMethod 不會立刻執行 |  |
| `sched.primary-thread` | 各種入口的 Bukkit.isPrimaryThread() |  |
| `sched.current-tick` | getCurrentTick 每個 tick 剛好加一，同一個 tick 內不變 |  |
| `sched.current-tick-in-events` | 八個地點的事件讀到的 getCurrentTick 都不會倒退，而且和同步工作一致 | `enough_events` |
| `sched.disable-plugin` | 停用外掛後同步與非同步計時器、延後工作都消失，而且不能再排 | `async_stopped` |
| `sched.query-state` | isQueued、isCurrentlyRunning 與 getPendingTasks |  |
| `sched.async-then-sync` | 非同步讀資料、回到同步套用、再轉非同步的常見寫法 |  |
| `sched.exception-in-timer` | 計時器丟出例外後仍會繼續執行，也不影響別的工作 |  |
| `sched.nested-run-task` | 工作內再排 runTask 的執行 tick |  |
| `sched.run-task-from-event` | 在八個地點的事件內呼叫 runTask，全部在主執行緒依登記順序執行 | `enough_events` |
| `sched.legacy-methods` | scheduleSyncDelayedTask、scheduleSyncRepeatingTask、cancelTask 等舊方法 | `repeated` |
| `sched.async-timer` | runTaskTimerAsynchronously 不在主執行緒，取消後停止 |  |
| `sched.thread-local` | 把 ThreadLocal 當成全域變數：同步工作寫入，事件與指令讀得到 |  |

## 事件（25）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `event.priority-order` | 六種優先順序由 LOWEST 執行到 MONITOR |  |
| `event.same-priority-order` | 相同優先順序依註冊順序執行 |  |
| `event.cancel-and-ignore` | 取消後 ignoreCancelled 的監聽者被跳過，取消狀態被撤回後恢復 |  |
| `event.nested` | 處理函式內再觸發其他事件，巢狀事件立刻執行完才回來 |  |
| `event.recursive` | 處理函式內再觸發同一種事件 |  |
| `event.handler-exception` | 處理函式丟例外時其他監聽者照常執行，呼叫端不受影響 |  |
| `event.custom-result` | 呼叫端在 callEvent 後立刻讀到處理函式改過的值 |  |
| `event.register-during-event` | 處理函式內註冊新的監聽者，從下一次事件開始生效 |  |
| `event.unregister-during-event` | 處理函式內取消註冊後面的監聽者與自己 |  |
| `event.async-event` | 非同步事件在呼叫它的執行緒上執行 |  |
| `event.wrong-thread` | 在主執行緒觸發非同步事件、在其他執行緒觸發同步事件 |  |
| `event.block-break` | Player.breakBlock 觸發 BlockBreakEvent，取消後方塊還在 |  |
| `event.water-flow` | 取消自然發生的水流事件，水不會流出去 |  |
| `event.creature-spawn-cancel` | 取消 CreatureSpawnEvent 後實體不存在 |  |
| `event.damage-modify` | 修改與取消傷害事件，呼叫後立刻讀到血量 |  |
| `event.death-drops` | 死亡事件改掉掉落物，地上只有改過的物品 |  |
| `event.hopper-cancel` | 取消漏斗搬運事件時物品留在原處，放行後全部搬完且數量不變 | `cancelled_some` |
| `event.player-move` | 玩家封包引起的 PlayerMoveEvent：來源、目的地與玩家目前位置 |  |
| `event.no-interleave` | 八個地點同時觸發巢狀事件，外層與內層不會被別的事件插隊 | `enough_events` |
| `event.chunk-load` | 第一次產生的區塊觸發一次 ChunkLoadEvent |  |
| `event.item-spawn-cancel` | 取消掉落物生成後世界上沒有這個物品 |  |
| `event.command-preprocess` | 玩家輸入指令觸發的事件可以改寫內容或取消 |  |
| `event.chat` | Player.chat 觸發聊天事件，內容可以改寫 |  |
| `event.explosion` | BlockExplodeEvent 清空清單後沒有方塊被破壞，放行後會破壞 |  |
| `event.handler-list` | HandlerList 查得到外掛的監聽者，取消註冊後立刻消失 |  |

## 共享狀態（16）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `shared.hashmap-counter` | 多個地點同時累加同一個 HashMap，不會少算 | `enough_events` |
| `shared.hashmap-growth` | 多個地點同時放入不同的鍵，擴容後沒有遺失 | `enough_events` |
| `shared.economy-transfer` | 經濟轉帳：先查餘額再扣款入帳，總額守恆而且沒有負數 | `enough_events`、`enough_transfers` |
| `shared.two-plugins-one-service` | 兩個外掛的監聽者同時使用同一個服務，總額守恆 | `enough_events`、`other_plugin_worked` |
| `shared.pay-with-event` | 轉帳中途觸發另一個事件，事件看到的一定是剛好一筆進行中的交易 | `enough_events` |
| `shared.claim-once` | 先查 contains 再 add：每個獎勵只會發一次 | `enough_events` |
| `shared.cooldown` | 以 getCurrentTick 記錄冷卻時間，十個 tick 內不會再次放行 | `enough_events`、`enough_grants` |
| `shared.per-tick-limit` | 每 tick 最多三次的限制是全伺服器共用 | `enough_events`、`limit_reached` |
| `shared.arraylist-append` | 多個地點同時加到同一個 ArrayList，不會遺失或出現 null | `enough_events` |
| `shared.iterate-while-modify` | 一個地點走訪集合時另一個地點修改，不會發生 ConcurrentModificationException | `enough_events` |
| `shared.lru-cache` | LinkedHashMap 當作有上限的快取，大小與內容一致 | `enough_events` |
| `shared.single-thread-illusion` | 事件、同步工作、玩家移動、指令全部互斥，任何時刻只有一段外掛程式碼在執行 | `commands`、`enough_events`、`moves`、`tasks` |
| `shared.atomic-across-remote-read` | 處理函式中途讀取別的地點的方塊，前後仍是同一段不可分割的操作 | `enough_events` |
| `shared.virtual-inventory` | 多個地點同時在兩個虛擬物品欄之間搬物品，總數守恆 | `enough_events` |
| `shared.scoreboard-score` | 多個地點同時把同一個記分板分數加一 | `enough_events` |
| `shared.config-statistics` | 多個地點同時更新同一份 YamlConfiguration 的統計值 | `enough_events` |

## 跨區存取（29）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `cross.task-all-players-blocks` | 一個同步工作走訪全部線上玩家，改掉每個人腳邊的方塊並立刻讀回 |  |
| `cross.event-writes-remote-block` | 事件處理函式改別的地點的方塊，立刻讀回，對方的事件也看得到 |  |
| `cross.event-reads-all-sites` | 一個事件處理函式讀取全部地點的方塊與實體 |  |
| `cross.remote-chest` | 事件把物品放進別的地點的箱子，對方與同步工作都讀得到 |  |
| `cross.chest-transfer-conservation` | 八個地點的事件同時在彼此的箱子之間搬物品，總數守恆 | `enough_events`、`enough_moves` |
| `cross.remote-counter` | 多個地點的事件對別處區塊的 PDC 計數讀取後加一，沒有遺失 | `enough_events` |
| `cross.player-item-exchange` | 事件把物品從一位玩家交給遠方另一位玩家，總數守恆 | `enough_events`、`enough_moves` |
| `cross.give-all-players` | 事件處理函式給全部線上玩家物品 |  |
| `cross.spawn-and-remove` | 同步工作在八個地點生成實體，立刻有效、查得到，移除後立刻消失 |  |
| `cross.spawn-remote-from-event` | 事件在別的地點生成實體，對方的事件立刻查得到 |  |
| `cross.world-entity-list` | World.getEntities 與 getEntitiesByClass 一次涵蓋所有地點 |  |
| `cross.nearby-entities` | getNearbyEntities 的多種寫法在別的地點得到相同數量 |  |
| `cross.remote-entity-state` | 事件修改別的地點實體的名稱、血量、PDC 與標籤 |  |
| `cross.unloaded-chunk` | 同步工作與事件對未載入的區塊呼叫 getChunkAt，立刻可用 |  |
| `cross.unloaded-highest-block` | 未載入位置的 getHighestBlockAt 與 getHighestBlockYAt |  |
| `cross.unloaded-block-write` | 事件直接改未載入位置的方塊，之後的同步工作讀得到 |  |
| `cross.break-and-drops` | breakNaturally 在每個地點都掉出剛好一個物品 |  |
| `cross.dropped-item-conservation` | 八個地點各丟十疊物品，合併後總數不變 |  |
| `cross.remote-sign` | 改別的地點的告示牌：BlockState.update 回傳值與讀回的文字 |  |
| `cross.remote-physics` | 事件在別的地點放紅石方塊，紅石燈立刻亮；移除後熄滅 |  |
| `cross.fill-area` | 同步工作一次改四千多個方塊，跨越多個未載入的區塊 |  |
| `cross.loaded-chunks` | World.getLoadedChunks 包含每個地點，走訪實體與方塊實體不出錯 |  |
| `cross.chunk-async-callback` | getChunkAtAsync 完成後在主執行緒回呼，區塊已載入 |  |
| `cross.chunk-ticket` | 外掛區塊票券讓遠方區塊保持載入，移除後查不到 |  |
| `cross.chunk-snapshot-async` | 同步取得區塊快照，非同步讀取 |  |
| `cross.off-thread-access` | 在非同步執行緒改世界、傳送、執行指令時丟出的例外 |  |
| `cross.world-frozen-in-task` | 同步工作執行期間，所有地點的紅石都停住 | `clocks_are_running` |
| `cross.world-frozen-in-event` | 事件讀過別的地點之後，直到處理函式結束那裡都停住 |  |
| `cross.remote-explosion` | 事件在別的地點製造爆炸，呼叫後立刻讀到結果 |  |

## 傳送（24）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `tp.sync-in-task` | 同步工作內 teleport() 到未載入的遠方，回傳值與下一行的 getLocation() |  |
| `tp.self-in-move-event` | PlayerMoveEvent 內把自己傳到遠方，事件結束後仍留在新位置 |  |
| `tp.other-in-event` | 事件內把遠方的玩家傳到自己這裡，立刻在附近查得到 |  |
| `tp.event-fields` | PlayerTeleportEvent 的來源、目的地與原因 |  |
| `tp.event-cancel` | 取消傳送事件：回傳 false，位置不變 |  |
| `tp.event-redirect` | 傳送事件改掉目的地，呼叫後立刻在新的目的地 |  |
| `tp.move-event-set-to` | 修改 PlayerMoveEvent 的目的地到遠方 |  |
| `tp.move-event-cancel` | 取消 PlayerMoveEvent 後玩家回到原本的位置與角度 |  |
| `tp.death-and-respawn` | 死亡後由客戶端要求重生，重生事件把位置改到遠方 |  |
| `tp.respawn-now` | 外掛呼叫 spigot().respawn()，下一行就已經在重生點 |  |
| `tp.respawn-point` | setRespawnLocation 設定後重生在指定位置 |  |
| `tp.cross-world` | 傳送到另一個世界再回來，立刻換到新世界並觸發 PlayerChangedWorldEvent |  |
| `tp.cross-world-from-event` | 事件內把遠方的玩家傳到另一個世界 |  |
| `tp.entity-between-sites` | 同步工作與事件把動物傳到其他已載入的地點，同一個物件仍然有效而且立刻找得到 |  |
| `tp.entity-to-unloaded` | 把動物傳到未載入的位置：回傳值、物件狀態，以及之後再傳一次的結果 |  |
| `tp.entity-cross-world` | 把動物傳到另一個世界已載入的位置，再傳回來 |  |
| `tp.vehicle-with-passenger` | 有乘客的載具傳到其他地點：一般傳送與 RETAIN_PASSENGERS |  |
| `tp.riding-player` | 騎乘中的玩家：傳送玩家、傳送載具 |  |
| `tp.gather-all` | 一個工作把全部玩家集合到同一點，立刻都在附近，再各自送回 |  |
| `tp.swap` | 交換兩位遠距玩家的位置 |  |
| `tp.chain` | 同一個 tick 內連續傳送三次，每次都立刻生效，最後一次算數 |  |
| `tp.async-api` | teleportAsync 完成後回傳 true，在主執行緒回呼 |  |
| `tp.velocity-and-state` | 傳送後保留血量、經驗、物品；方向依目的地 |  |
| `tp.many-players-many-rounds` | 八位玩家各自在移動事件內傳送到隨機地點，每次都立刻到達 |  |

## 指令（22）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `cmd.plugin-command` | 由外掛以主控台身分執行外掛指令：參數、別名、回傳值與執行緒 |  |
| `cmd.returns-false` | 處理函式回傳 false、指令不存在時 dispatchCommand 的回傳值 |  |
| `cmd.throws` | 處理函式丟例外時 dispatchCommand 的行為 |  |
| `cmd.from-player` | 玩家執行外掛指令，處理函式把自己傳到遠方 |  |
| `cmd.permission` | 沒有權限時處理函式不會執行，加上附加權限後可以 |  |
| `cmd.tab-complete` | 外掛與原版指令的補全結果 |  |
| `cmd.nested` | 指令處理函式內再執行其他指令：回傳值、巢狀指令生效的時機、最外層結束後的結果 |  |
| `cmd.from-event` | 事件處理函式執行指令，改別的地點並立刻讀回 |  |
| `cmd.dynamic-register` | 執行期把指令加入 CommandMap，可以執行與查詢 |  |
| `cmd.brigadier` | 以 Paper 的 Commands API 註冊的指令：正常參數、超出範圍的參數 |  |
| `cmd.vanilla-blocks` | setblock、fill、clone |  |
| `cmd.vanilla-entities` | summon、選擇器、tag、data merge、kill |  |
| `cmd.vanilla-player` | give、clear、effect、experience、gamemode、enchant 對遠方玩家立刻生效 |  |
| `cmd.vanilla-teleport` | tp 指令傳送玩家與實體，下一行就在目的地 |  |
| `cmd.vanilla-scoreboard` | scoreboard 與 team 指令，API 立刻讀到結果 |  |
| `cmd.vanilla-execute` | execute 的 as、at、if block、store |  |
| `cmd.vanilla-world` | time、weather、gamerule、difficulty、forceload、worldborder |  |
| `cmd.vanilla-bossbar` | bossbar 指令與 API 看到同一個 Boss Bar |  |
| `cmd.vanilla-eventually` | 同步工作執行原版指令，二十個 tick 後再檢查效果；只看有沒有生效，不看時機 |  |
| `cmd.player-as-operator` | 管理員玩家執行原版指令，取消管理員後失效 |  |
| `cmd.all-sites` | 一個指令改變全部地點，回傳後都已完成 |  |
| `cmd.console-stdin` | 從主控台標準輸入打進來的外掛指令 |  |

## 啟用、加入與關閉（4）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `life.enable-order` | onLoad、onEnable、ServerLoadEvent 的順序與當時狀態 |  |
| `life.join-event` | 每位玩家加入都觸發一次 PlayerJoinEvent，當下在線上而且有效 |  |
| `life.quit-event` | 每位玩家離線都觸發一次 PlayerQuitEvent，記下當時的執行緒、查詢結果與物品欄大小 |  |
| `life.disable` | 伺服器關閉時的 onDisable：執行緒、isEnabled、不能再排工作、仍讀得到世界 |  |

## 伺服器 API（32）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `api.player-lookup` | 線上玩家的各種查詢方式 |  |
| `api.scoreboard-own` | 自訂記分板：目標、分數、顯示位置、指派給玩家 |  |
| `api.scoreboard-team` | 主記分板隊伍：成員、前綴、友軍傷害、解散 |  |
| `api.boss-bar` | Boss Bar 顯示給全部玩家、更新進度、移除 |  |
| `api.permission-attachment` | 附加權限立刻生效，子權限、覆寫與移除 |  |
| `api.permission-timed` | 有期限的附加權限到期後自動移除 |  |
| `api.services` | 服務註冊、優先順序、跨外掛取得與取消註冊 |  |
| `api.plugin-messaging` | 外掛訊息頻道的註冊、收訊與送訊 |  |
| `api.metadata` | 方塊、實體、玩家的 metadata，不同事件之間共用 |  |
| `api.pdc` | 物品、實體、區塊、方塊實體、玩家、世界的持久資料 |  |
| `api.item-meta` | 物品名稱、說明、附魔，經過位元組與 YAML 序列化後相同 |  |
| `api.player-inventory` | 玩家物品欄：放滿、剩餘、移除、裝備 |  |
| `api.menu` | 開關選單：開啟與關閉事件、InventoryHolder、檢視者 |  |
| `api.menu-shared` | 兩位遠距玩家同時開同一個選單，一人放入的物品另一人立刻看得到 |  |
| `api.chest-menu` | 玩家開啟遠方的箱子，關閉後檢視者歸零 |  |
| `api.config` | 預設設定檔、寫回、重新載入與外掛內的資源檔 |  |
| `api.plugin-cycle` | 執行期停用再啟用外掛：監聽者、服務、指令與事件 | `listening_after`、`listening_before` |
| `api.plugin-load` | 執行期從檔案載入新的外掛並啟用，指令可用 | `listening` |
| `api.world-create-unload` | 執行期建立世界、放方塊、玩家進出、卸載 |  |
| `api.world-save-reload` | 卸載並存檔後重新建立同名世界，方塊與箱子內容還在 |  |
| `api.world-from-event` | 在自然發生的事件內建立與卸載世界 |  |
| `api.custom-generator` | 外掛自訂的區塊產生器 |  |
| `api.recipe` | 新增配方、合成、移除 |  |
| `api.world-settings` | 遊戲規則、時間、天氣、難度、世界邊界改完立刻讀到 |  |
| `api.player-state` | 同步工作修改全部玩家的血量、飽食度、經驗、模式與藥水效果 |  |
| `api.visibility` | hidePlayer 與 showPlayer 立刻反映在 canSee |  |
| `api.block-data` | 有方向的方塊資料寫入遠方後讀回相同 |  |
| `api.structure` | 把一塊區域存成結構，貼到別的地點 |  |
| `api.advancement` | 授予進度條件，立刻完成並觸發事件 |  |
| `api.broadcast` | 廣播的收件人數與玩家訊息 |  |
| `api.server-info` | TPS、世界清單、停止狀態等查詢不出錯 |  |
| `api.entity-in-event-map` | 以玩家與實體當作 HashMap 的鍵，換地點後仍找得到 |  |

## 鎖與等待（11）

| 代號 | 說明 | 只檢查條件 |
| --- | --- | --- |
| `lock.fire-event-while-locked` | 持有外掛自己的鎖時觸發事件，監聽者與同步工作也要同一把鎖 | `enough_events` |
| `lock.remote-write-while-locked` | 持有自己的鎖時改別的地點的方塊，其他地點的事件正在等同一把鎖 | `enough_events` |
| `lock.try-lock-never-fails` | 同步事件之間 tryLock 一定成功，因為原版同一時間只有一個處理函式 | `enough_events` |
| `lock.shared-with-async` | 事件與非同步執行緒搶同一把鎖，計數正確也不會卡住 | `async_worked`、`enough_events` |
| `lock.async-waits-for-sync` | 五十個非同步工作同時等待 callSyncMethod，全部完成 |  |
| `lock.event-waits-for-async` | 事件處理函式等待非同步工作的結果，同一個 tick 內完成 |  |
| `lock.event-waits-for-async-task` | 事件處理函式把工作交給已經在執行的 runTaskAsynchronously 工作並等待結果 |  |
| `lock.event-waits-for-async-event` | 處理函式等待的非同步工作會觸發非同步事件，監聽者不可以被擋住 |  |
| `lock.many-events-wait` | 多個地點的事件都在等非同步結果，全部完成而且沒有逾時 | `enough_events` |
| `lock.semaphore-handover` | 同步與非同步輪流用 Semaphore 交棒二十次 |  |
| `lock.two-locks` | 事件依相同順序取得兩把鎖，並在持鎖時讀取別的地點 | `enough_events` |
