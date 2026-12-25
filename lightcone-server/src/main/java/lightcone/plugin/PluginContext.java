package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;

/** 一條 tick 執行緒執行外掛時的狀態，只有自己會存取。 */
public final class PluginContext {

    /** 目前在第幾層排隊的外掛程式碼內。 */
    int depth;
    /** 第幾次從核心進入排隊的外掛。只用來比較是否相同。 */
    int task;
    /** 正在執行標示支援區域執行緒的監聽者：不論外層是不是排隊的外掛，它都只能存取目前的區域。 */
    boolean suspended;
    /** 持有幾把區塊系統的區域鎖。持有時不可以等待：協調器查不到這種鎖的擁有者。 */
    int areaLocks;

    /** 這條執行緒等待過幾次權杖。只用來比較前後是否相同，溢位沒有影響。 */
    int waits;
    /** 取得權杖時的 tick，見 {@link PluginTick}。 */
    int tick;
    /** 正在執行的排隊外掛；都結束後是最後一個。只在診斷時使用。 */
    String plugin;

    /** 外掛換掉了這條執行緒的類別載入器，離開外掛時要換回 {@link #ownLoader}。 */
    boolean loaderReplaced;
    ClassLoader ownLoader;

    /** 下一個執行的指令由玩家或主控台直接輸入，不是從 API 呼叫。 */
    boolean typed;

    /** 第幾個工作單位。只用來比較是否相同。 */
    int unit;
    /** 是否在協調器登記為正在執行區域。 */
    boolean inUnit;
    /** 登記時的區域；全域區域、啟動與關閉伺服器的執行緒是 null。 */
    ThreadedRegion<TickRegionData, TickRegionSectionData> home;

    /** 這個工作單位內取得過別的區域，獨占會保留到工作單位結束。 */
    boolean retained;
    /** 這個工作單位內，標示支援區域執行緒的外掛取得了存取別的區域的權利，見 {@link NativeAccess}。 */
    boolean lent;
    /** 標示支援的外掛在這個工作單位內等不到，之後新的存取都不再取得。 */
    boolean gaveUp;
    /** 第一次等不到時的呼叫堆疊。 */
    StackTraceElement[] gaveUpAt;
    /** 取得權杖時的 {@link PluginGate#overtakes}。 */
    int overtakes;
    /** 正在執行哪一種外掛行為，見 {@link NativeAccess#enterGoal}；沒有時是 null。 */
    NativeAccess.GoalKind goal;
    /** 這次執行區域的期間，已經有生物在行為開始前等不到權杖。 */
    boolean missedGoals;
    /** 這個工作單位內標記為執行中的其他區域，依取得順序。 */
    final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> borrowed = new ArrayList<>();
    /** 這個工作單位內，每個世界最近一次取得的區域。 */
    final Map<ServerLevel, ThreadedRegion<TickRegionData, TickRegionSectionData>> latest = new Reference2ObjectOpenHashMap<>();
    /** 為了在沒有區域的位置建立區域而加的工作參照。 */
    final List<Reference> references = new ArrayList<>();

    /** 不是 null 時正在整個卸下區塊，實體離開的通知先留在這裡，見 {@link ChunkSteps#beginUnload}。 */
    List<Runnable> leaving;

    /** 這個操作留到安全點的事件，見 {@link TrackingEvents}。 */
    final ArrayDeque<TrackingEvents.Untracked> untracked = new ArrayDeque<>();
    final ArrayDeque<ChunkMap.TrackedEntity> unpaired = new ArrayDeque<>();

    /** 啟動與關閉伺服器的執行緒沒有自己的區域欄位，切換後的區域放在這裡。 */
    public ThreadedRegion<TickRegionData, TickRegionSectionData> region;
    public RegionizedWorldData worldData;

    /** 玩家在哪一層外掛程式碼裡被移到別的區域。 */
    public record Departure(PluginContext context, int unit, int task, int depth) {}

    record Reference(ServerLevel world, long chunkKey) {}

    static PluginContext current() {
        return ((TickThread)Thread.currentThread()).lightcone$plugins;
    }

    /** 已經有權利存取別的區域，目前區域可能不是 {@link #home}。 */
    boolean mayRoam() {
        return this.lent || this.depth != 0 || this.retained;
    }

    public static boolean inPluginCode() {
        return Thread.currentThread() instanceof TickThread thread && thread.lightcone$plugins.depth != 0 && !thread.lightcone$plugins.suspended;
    }
}
