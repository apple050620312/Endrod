package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import lightcone.config.LightConeConfig;
import net.minecraft.world.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * 排隊的外掛在自己的執行緒上呼叫 API。Paper 不檢查大部分的讀寫，外掛也習慣這樣用，所以照樣放行；讀到的內容可能剛好改到一半，
 * 寫入也可能和伺服器互相蓋過，和在 Paper 上一樣。標示支援區域執行緒的外掛仍會收到例外，只有兩種情況一起放行：它用
 * {@code BukkitScheduler} 排的非同步工作（Folia 連排都不能排），以及排隊外掛的非同步工作呼叫到它的程式碼。
 *
 * <p>是否放行看的是哪個檢查失敗，不是外掛呼叫了哪個方法。確定不需要目前區域的檢查才列進來，沒列出的一律拒絕。加入與移除實體、
 * 傳送、上下載具、死亡、丟出物品與打開畫面都不放行，而且要在第一個修改之前就拒絕，否則會停在改了一半的狀態。
 *
 * <p>修改方塊也不放行：方塊實體的 tick 清單、廣播清單、鄰居更新和排程 tick 屬於各個區域，背景執行緒沒有目前區域。Paper 的結果
 * 不一定：不帶物理更新的 {@code setType} 會成功；帶物理更新時，寫入方塊之後才丟出例外；告示牌與箱子的 {@code update} 回傳
 * {@code true}，內容卻沒有寫進去。這裡一律丟出例外，方塊不變。
 *
 * <p>區域執行緒不適用。在那裡存取別的區域時，一定要先取得那個區域。
 */
public final class AsyncReads {

    /** 取得實體的內部物件時，檢查失敗的說明。之後直接讀寫那個物件都沒有檢查。 */
    private static final String ENTITY_STATE = "Accessing entity state off owning region's thread";
    private static final String ENTITY_PACKAGE = "org.bukkit.craftbukkit.entity.";

    /** 可以放行的檢查：類別與方法。只能加入不需要目前區域的方法。 */
    private static final Map<String, Set<String>> CHECKS = Map.of(
        "io.papermc.paper.entity.PaperSchoolableFish", Set.of("getHandle"),
        "org.bukkit.craftbukkit.CraftWorld", Set.of(
            "getChunkAt", "getHighestBlockYAt", "getForceLoadedChunks", "isChunkForceLoaded", "refreshChunk",
            // 只寫入單一欄位，或寫入的地方自己有鎖
            "setBiome", "setChunkForceLoaded", "setClearWeatherDuration", "setWeatherDuration", "setThunderDuration", "setStorm", "setThundering",
            "setClockPaused", "setClockRate", "setHardcore", "setSpawnLimit", "setTicksPerSpawns",
            // 修改之前一定先觸發同步事件，會在那裡被拒絕
            "setGameRule", "setGameRuleValue"),
        "org.bukkit.craftbukkit.block.CraftBlock", Set.of(
            "getBlockState", "getBiome", "getComputedBiome", "setBiome", "getBlockPower", "isBlockFaceIndirectlyPowered", "rayTrace", "canPlace"),
        "org.bukkit.craftbukkit.block.CraftBlockState", Set.of("getDrops"),
        "lightcone.region.OwnedQueries", Set.of("ensureSearchable", "mustClip", "mustSkip"),
        "net.minecraft.world.entity.projectile.Projectile", Set.of("getOwnerRaw"));

    /** 檢查本身所在的類別，下一層才是要求檢查的方法。 */
    private static final Set<String> CHECKERS = Set.of(
        AsyncReads.class.getName(), "ca.spottedleaf.moonrise.common.util.TickThread", "io.papermc.paper.threadedregions.RegionizedServer");

    /** 外掛可能把方法參照直接交給執行緒池，那時堆疊上只剩下隱藏的類別屬於外掛。 */
    private static final StackWalker STACK = StackWalker.getInstance(
        Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE, StackWalker.Option.SHOW_HIDDEN_FRAMES));
    /** 目前執行緒正在執行可以放行的非同步工作。 */
    private static final ThreadLocal<Boolean> QUEUED_TASK = new ThreadLocal<>();
    /** 確認過一次之後，同一條執行緒接下來這麼多次讀寫不再走訪堆疊。 */
    static final int TRUSTED_CALLS = 64;
    /**
     * 目前執行緒剛確認過由排隊的外掛呼叫，還可以直接放行幾次。走訪一次堆疊約 1 微秒，外掛在背景掃描大量方塊時會慢上好幾倍。
     *
     * <p>執行緒池的執行緒中途可能換成別的工作，所以只用在方塊與世界的讀寫，多放行幾次也不會改到別的東西。取得實體之後什麼都能做，
     * 所以取得實體、以及判斷要不要拒絕操作時，仍然每次都走訪堆疊。
     */
    private static final ThreadLocal<int[]> TRUSTED = ThreadLocal.withInitial(() -> new int[1]);

    private AsyncReads() {}

    /** 執行非同步工作前後呼叫。 */
    public static void enterTask(final Plugin owner) {
        if (PluginTiers.mayUseScheduler(owner)) {
            QUEUED_TASK.set(Boolean.TRUE);
        }
    }

    public static void exitTask() {
        if (PluginTiers.isActive()) {
            QUEUED_TASK.remove();
        }
    }

    /**
     * 目前執行緒可能適用這裡的規則。不走訪堆疊，不知道呼叫的是哪個外掛。
     *
     * <p>沒有排隊的外掛時，只有標示支援的外掛排的非同步工作適用；產生地形等伺服器自己的執行緒照原本的方式執行。
     */
    public static boolean mayApply() {
        return !TickThread.isTickThread() && (PluginTiers.hasQueued() || PluginTiers.isActive() && QUEUED_TASK.get() != null)
            && LightConeConfig.get().plugins.asyncAccess();
    }

    /** {@link #CHECKS} 列出的方法在檢查擁有權之前呼叫，已經確認過就不必檢查。回答 {@code false} 時照樣檢查，由 {@link #isAllowed} 確認。 */
    public static boolean isConfirmed() {
        return mayApply() && isTrusted();
    }

    private static boolean isTrusted() {
        if (QUEUED_TASK.get() != null) {
            return true;
        }
        final int[] left = TRUSTED.get();
        if (left[0] == 0) {
            return false;
        }
        --left[0];
        return true;
    }

    private static boolean trust(final boolean queued) {
        if (queued) {
            TRUSTED.get()[0] = TRUSTED_CALLS;
        }
        return queued;
    }

    /** 目前的呼叫是由排隊的外掛在自己的執行緒上發出。 */
    public static boolean isQueuedCaller() {
        return mayApply() && (QUEUED_TASK.get() != null || STACK.walk(frames -> isQueuedCaller(frames.iterator())));
    }

    private static boolean isQueuedCaller(final Iterator<StackWalker.StackFrame> frames) {
        while (frames.hasNext()) {
            final PluginMeta owner = PluginTiers.ownerOf(frames.next().getDeclaringClass());
            if (owner != null) {
                return PluginTiers.isQueued(owner);
            }
        }
        return false;
    }

    /** 擁有權檢查失敗、要丟出例外之前呼叫。 */
    public static boolean isAllowed(final String reason) {
        return ENTITY_STATE.equals(reason) ? isQueuedCaller() : isAllowed();
    }

    /** 不知道檢查說明時使用。 */
    public static boolean isAllowed() {
        return mayApply() && STACK.walk(stream -> {
            final Iterator<StackWalker.StackFrame> frames = stream.iterator();
            StackWalker.StackFrame check = frames.next();
            while (frames.hasNext() && CHECKERS.contains(check.getClassName())) {
                check = frames.next();
            }
            return isListed(check.getClassName(), check.getMethodName()) && (QUEUED_TASK.get() != null || trust(isQueuedCaller(frames)));
        });
    }

    private static boolean isListed(final String type, final String method) {
        return type.startsWith(ENTITY_PACKAGE) ? method.equals("getHandle") : CHECKS.getOrDefault(type, Set.of()).contains(method);
    }

    /** 屬於目前區域，或是排隊的外掛在自己的執行緒上存取。不屬於目前區域就當成不存在的地方使用，否則外掛會讀到不存在，甚至因此清掉它。 */
    public static boolean canSee(final Entity entity) {
        return TickThread.isTickThreadFor(entity) || isQueuedCaller();
    }

    /**
     * Paper 不允許在背景執行、這裡卻做得到的操作。只對排隊的外掛丟出例外，其他呼叫者照舊。
     *
     * @throws IllegalStateException 由排隊的外掛在自己的執行緒上呼叫
     */
    public static void denyAsync(final String operation) {
        if (isQueuedCaller()) {
            throw new IllegalStateException("Asynchronous " + operation + "!");
        }
    }
}
