package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 流程需要伺服器做的事。每個方法都立刻返回，實際動作在擁有該資料的執行緒上進行，
 * 完成或失敗都透過 future 回報。
 */
public interface ServerOps {

    /** 已經生成的測試生物。 */
    interface Mob {
        UUID uuid();

        String type();
    }

    /** {@code paper}、{@code folia}、{@code canvas} 或 {@code lightcone}。 */
    String serverKind();

    default boolean hasRegions() {
        return !this.serverKind().equals("paper");
    }

    /** 檢查生物與物品種類能不能用，不合格時丟出 {@link IllegalArgumentException}。 */
    void validate(Scenario scenario);

    /** 套用遊戲規則、時間、天氣與難度，並確認視距與模擬距離。 */
    CompletableFuture<Void> applyWorldRules(Scenario scenario);

    /** 在空白的區塊放置方塊，再掃描一次。 */
    CompletableFuture<ChunkPlan.Scan> place(ChunkPlan chunk);

    /** 載入區塊並掃描。 */
    CompletableFuture<ChunkPlan.Scan> scan(ChunkPlan chunk);

    /** 只掃描已經載入的區塊，沒有載入時結果是 {@code null}。 */
    CompletableFuture<ChunkPlan.Scan> scanIfLoaded(ChunkPlan chunk);

    int onlinePlayers();

    /** 設定遊戲模式與無敵、清空背包，再放入 {@code drop} 指定的物品。結果是背包裡該物品的總數。 */
    CompletableFuture<Integer> setupPlayer(String name, boolean creative, Scenario.ItemDrop drop);

    CompletableFuture<Boolean> teleport(String name, Position to);

    /** 不在線上時結果是 {@code null}。 */
    CompletableFuture<Position> position(String name);

    /** 在同一個區塊依序生成。 */
    CompletableFuture<List<Mob>> spawn(int chunkX, int chunkZ, List<MobSpec> specs);

    CompletableFuture<Void> remove(Collection<Mob> mobs);

    /** 逐一在擁有生物的執行緒上確認，回傳還在世界裡的數量。 */
    CompletableFuture<Integer> countAlive(Collection<Mob> mobs);

    /** 放入漏斗物品、啟動時鐘並開始每 tick 計數。結果是實際放入的物品數。 */
    CompletableFuture<Integer> startRigs(SiteCounter counter);

    void stopRigs(SiteCounter counter);

    CompletableFuture<Boolean> sameRegion(int chunkXA, int chunkXB);

    /** 丟出一整疊；身上沒有該物品或不在線上時略過。 */
    CompletableFuture<Void> dropStack(String name, String item);

    /** 等所有由 {@link #dropStack} 丟出的物品落地、被撿起或隨區塊存檔。 */
    CompletableFuture<Void> itemsSettled();

    /** 停止所有排程，還沒執行的動作不再執行。 */
    void cancelAll();
}
