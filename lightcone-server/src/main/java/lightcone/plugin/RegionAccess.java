package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.command.Functions;
import lightcone.config.LightConeConfig;
import lightcone.region.RegionReferences;
import lightcone.schedule.GlobalTurns;
import lightcone.world.WorldUnloadedException;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * 讓排隊的外掛存取別的區域：取得獨占、把對方標記為執行中，再把執行緒的「目前區域」換過去。
 *
 * <p>核心大量使用「目前區域」的資料，所以寫入時必須真的換過去；只讀取區塊時不換。離開外掛程式碼時換回來，標記則保留到
 * 工作單位結束，因為核心可能還拿著其他區域的物件。
 *
 * <p>沒有任何排隊的外掛時，這裡的每個入口都只讀一個欄位就結束。
 */
public final class RegionAccess {

    private static final long REGION_WAIT_NANOS = TimeUnit.SECONDS.toNanos(10L);
    /** 範圍不超過這麼多個 section 時逐一取得，沒有區域的位置也會停住，之後才能寫入。 */
    private static final int MAX_WALKED_SECTIONS = 256;
    private static final int MAX_ROUNDS = 8;
    private static volatile boolean closing;

    private RegionAccess() {}

    // ───── 工作單位 ─────

    /** @return 是否有登記；有的話必須以 {@link #endRegion} 結束。{@code region} 是 null 時用 {@code handle} 識別 */
    public static boolean beginRegion(final ThreadedRegion<TickRegionData, TickRegionSectionData> region, final Object handle) {
        if (!PluginTiers.isActive()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        PluginCalls.GATE.beginRegion(region == null ? handle : region);
        context.home = region;
        context.inUnit = true;
        context.missedGoals = false;
        return true;
    }

    /** 必須在區域標記為不執行、合併與分割都處理完之後呼叫。 */
    public static void endRegion() {
        final PluginContext context = PluginContext.current();
        TrackingEvents.clear(context);
        context.home = null;
        context.inUnit = false;
        try {
            Functions.passOn();
        } finally {
            PluginCalls.GATE.endRegion();
        }
    }

    /** 全域 tick 開始之前呼叫。 */
    public static void globalStart() {
        PluginCalls.GATE.startStopCount();
    }

    /** 全域 tick 結束，而且已經 {@link #endRegion} 之後呼叫。 */
    public static void globalEnd(final GlobalTurns turns) {
        turns.stopped(PluginCalls.GATE.endStopCount(), PluginCalls.GATE.releasedAt());
    }

    /**
     * 工作單位之間呼叫，剛結束的操作觸發的函式也在這裡執行。回來之後，下一個要處理的對象可能已經被移走，必須重新確認。
     *
     * @throws WorldUnloadedException 這個區域的世界已經卸載
     */
    public static void safepoint() {
        if (!PluginTiers.isActive()) {
            return;
        }
        final PluginContext context = PluginContext.current();
        if (context.depth == 0 && context.inUnit) {
            Functions.runDeferred(); // 歸還權杖之後才執行的話，中間會插進別的外掛與指令
            TrackingEvents.finish();
            release(context);
            PluginCalls.GATE.safepoint();
            WorldUnloadedException.check();
        }
    }

    /** 區域標記為不執行之前呼叫。 */
    public static void releaseBorrowed() {
        if (PluginTiers.isActive()) {
            TrackingEvents.finish();
            release(PluginContext.current());
        }
    }

    static void release(final PluginContext context) {
        context.lent = false;
        context.gaveUp = false;
        context.gaveUpAt = null;
        ++context.unit;
        if (!context.retained) {
            return;
        }
        context.retained = false;
        if (context.inUnit && TickRegionScheduler.getCurrentRegion() != context.home) {
            TickRegionScheduler.lightcone$switchRegion(context.home, null);
        }
        if (!context.references.isEmpty()) {
            for (final PluginContext.Reference reference : context.references) {
                RegionReferences.remove(reference.world(), reference.chunkKey());
            }
            context.references.clear();
        }
        context.latest.clear();
        for (int i = context.borrowed.size() - 1; i >= 0; --i) {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> region = context.borrowed.remove(i);
            region.regioniser.lightcone$releaseBorrowed(region);
        }
    }

    /** 關閉伺服器。必須在等待區域執行緒結束之前呼叫。 */
    public static void close() {
        closing = true;
        PluginCalls.GATE.close();
    }

    public static boolean isClosing() {
        return closing;
    }

    // ───── 擁有權檢查 ─────

    /** 目前區域已經符合時呼叫，確認這個區域現在真的可以存取。 */
    public static boolean confirm(final ThreadedRegion<TickRegionData, TickRegionSectionData> region) {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof TickThread thread)) {
            return true;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (region == context.home) {
            if (context.areaLocks == 0) {
                PluginCalls.GATE.checkOwned();
            }
            return true;
        }
        if (context.depth == 0 && (!context.inUnit || context.lent && NativeAccess.lost(context))) {
            return !context.inUnit;
        }
        return PluginCalls.GATE.mayAccess(region);
    }

    /**
     * 外掛結束後、工作單位結束前，核心可能因為跟著被移走的對象而換到別的區域。這時若原本的區域才符合檢查，就換回來。
     *
     * @return 有換回來；呼叫者要重新檢查一次
     */
    public static boolean returnHome() {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof TickThread thread)) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.depth != 0 || !context.retained || !context.inUnit || TickRegionScheduler.getCurrentRegion() == context.home) {
            return false;
        }
        TickRegionScheduler.lightcone$switchRegion(context.home, null);
        return true;
    }

    /** 在外掛程式碼內取得全域區域負責的資料，例如時間、天氣與主控台指令。 */
    public static boolean claimGlobal() {
        if (!mayClaim()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        if (context.areaLocks != 0) {
            return false;
        }
        return NativeAccess.attempt(context, () -> {
            touch(context, RegionizedServer.getGlobalTickData());
            return true;
        });
    }

    /** 在外掛程式碼內存取所有區域共用、又沒有同步的資料：先停住其他區域。 */
    public static void claimShared() {
        if (PluginTiers.isActive() && PluginContext.inPluginCode()) {
            final PluginContext context = PluginContext.current();
            if (context.areaLocks == 0) {
                touch(context, null);
            }
        }
    }

    /**
     * 目前區域不屬於 {@code world} 時，找出這個工作單位仍持有、屬於那個世界的區域。外掛在事件裡把對象移到別的世界後，
     * 核心會繼續處理同一個對象，這時目前區域已經換回原本的世界。
     *
     * @return 沒有持有時回傳 null
     */
    public static RegionizedWorldData heldWorldData(final ServerLevel world) {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof TickThread thread) || !thread.lightcone$plugins.retained) {
            return null;
        }
        final PluginContext context = thread.lightcone$plugins;
        ThreadedRegion<TickRegionData, TickRegionSectionData> region = context.latest.get(world);
        if (region == null && context.home != null && context.home.regioniser.world == world) {
            region = context.home;
        }
        return region == null ? null : region.getData().lightcone$worldData();
    }

    /**
     * 走訪追蹤清單時，輪到的實體是否已經不屬於這個區域。清單是走訪前的快照，不能用擁有權判斷：獨占期間別的區域也算擁有。
     */
    public static boolean hasLeft(final RegionizedWorldData worldData, final Entity entity) {
        if (!PluginTiers.isActive()) {
            return false;
        }
        returnHome();
        return !worldData.trackerEntities.contains(entity);
    }

    /** 是否可以在沒有持有任何區域時讀取別的世界的時間。 */
    public static boolean mayReadTime() {
        return PluginTiers.isActive() && mayClaim();
    }

    /**
     * 核心把工作排進「目前區域」、但沒有先檢查位置的地方呼叫，讓外掛觸發的工作排進該位置的區域。
     * 沒有區域的位置不會有已載入的方塊，目前區域屬於同一個世界時不必換。
     */
    public static void beforeQueue(final ServerLevel world, final BlockPos pos) {
        if (!PluginTiers.isActive() || !PluginContext.inPluginCode()) {
            return;
        }
        final int chunkX = pos.getX() >> 4;
        final int chunkZ = pos.getZ() >> 4;
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
        final ThreadedRegion<TickRegionData, TickRegionSectionData> current = TickRegionScheduler.getCurrentRegion();
        if (region != null ? region != current : current == null || current.regioniser.world != world) {
            claim(world, chunkX, chunkZ);
        }
    }

    /** 和 {@link #beforeQueue} 相同，用在核心自己一定從正確的區域呼叫、只有外掛直接呼叫才會用錯區域的方法。 */
    public static void beforeCall(final ServerLevel world, final BlockPos pos) {
        if (PluginContext.inPluginCode() && LightConeConfig.get().plugins.directCalls()) {
            beforeQueue(world, pos);
        }
    }

    /**
     * 外掛呼叫的核心方法要走訪「這個區域的玩家」時，改成走訪哪些玩家。
     *
     * <p>已經停住其他區域時一律是整個世界：目前區域這時只是外掛最後碰過的位置，和要找的範圍無關。
     *
     * @return null 代表照原本的方式，只走訪目前區域
     */
    public static List<ServerPlayer> playersInstead(final ServerLevel world) {
        if (!PluginContext.inPluginCode() || !PluginTiers.isActive() || !LightConeConfig.get().plugins.directCalls()) {
            return null;
        }
        if (!PluginContext.current().retained) {
            final RegionizedWorldData current = TickRegionScheduler.getCurrentRegionizedWorldData();
            if (current != null && current.world == world) {
                return null;
            }
            claimShared();
        }
        return world.players();
    }

    /**
     * 外掛不經過 Bukkit 拿到玩家、直接呼叫核心的方法時，先取得玩家所在的區域。
     *
     * @return 已經取得
     */
    public static boolean reached(final ServerPlayer player) {
        if (!PluginContext.inPluginCode()) {
            return NativeAccess.reached(player);
        }
        if (!LightConeConfig.get().plugins.directCalls()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        final PluginContext.Departure departure = player.lightcone$departure;
        if (departure != null && departure.context() == context && departure.task() == context.task && departure.depth() > context.depth) {
            return false; // 這一層做到一半，事件的處理函式把他傳走了
        }
        beforeEntity(player);
        return TickThread.isTickThreadFor(player);
    }

    /** 玩家移出目前區域時呼叫。不知道是誰傳送的，所以外層都不可以再動他。 */
    public static void departed(final ServerPlayer player) {
        departed(player, Integer.MAX_VALUE);
    }

    /** 排隊的外掛自己傳送完之後，同一層可以繼續操作他。 */
    static void departedHere(final ServerPlayer player) {
        departed(player, PluginContext.current().depth);
    }

    private static void departed(final ServerPlayer player, final int depth) {
        if (Thread.currentThread() instanceof TickThread thread) {
            final PluginContext context = thread.lightcone$plugins;
            player.lightcone$departure = new PluginContext.Departure(context, context.unit, context.task, depth);
        }
    }

    /** 不在 tick 執行緒上也可以讀取區塊裡的方塊實體。放置途中暫存的方塊只屬於那個區域，所以看不到。 */
    public static boolean readsAsync() {
        return !TickThread.isTickThread() && PluginTiers.hasQueued() && (LightConeConfig.get().plugins.directCalls() || LightConeConfig.get().plugins.asyncAccess());
    }

    /** 外掛要找玩家，範圍可能超出目前區域：全部玩家都在目前區域時不必停住其他區域。 */
    public static List<ServerPlayer> playersToSearch(final ServerLevel world) {
        final List<ServerPlayer> instead = playersInstead(world);
        if (instead != null || !PluginContext.inPluginCode() || !PluginTiers.isActive() || !LightConeConfig.get().plugins.directCalls()) {
            return instead;
        }
        if (world.players().size() == world.getCurrentWorldData().getLocalPlayers().size()) {
            return null;
        }
        claimShared();
        return world.players();
    }

    /** 外掛要送封包給附近的玩家：只讀位置，不必停住其他區域。 */
    public static List<ServerPlayer> playersToNotify(final ServerLevel world) {
        return PluginContext.inPluginCode() && PluginTiers.isActive() && LightConeConfig.get().plugins.directCalls()
            ? world.players() : world.getLocalPlayers();
    }

    /** 外掛結束後，核心還要繼續處理的對象已經被移到別的區域：換過去做完，工作單位結束時會換回來。 */
    public static void follow(final Entity entity) {
        if (PluginTiers.isActive() && !TickThread.isTickThreadFor(entity)) {
            claim(entity);
        }
    }

    /** 玩家與少數實體 API 原本不檢查擁有權，排隊的外掛從別的區域呼叫時必須先取得它所在的區域。 */
    public static void beforeEntity(final Entity entity) {
        if (PluginTiers.isActive() && PluginContext.inPluginCode() && !TickThread.isTickThreadFor(entity)) {
            claim(entity);
        }
    }

    /** 外掛拿著先前取得的物品欄操作時，目前區域可能已經換掉。 */
    public static void beforeInventory(final Container container) {
        if (!PluginTiers.isActive() || !PluginContext.inPluginCode()) {
            return;
        }
        switch (container) {
            case BlockEntity block when block.getLevel() instanceof ServerLevel world ->
                TickThread.ensureTickThread(world, block.getBlockPos(), "Cannot access inventory asynchronously");
            case CompoundContainer pair -> beforeInventory(pair.container1);
            case Inventory inventory -> TickThread.ensureTickThread(inventory.player, "Cannot access inventory asynchronously");
            case Entity entity -> TickThread.ensureTickThread(entity, "Cannot access inventory asynchronously");
            default -> {}
        }
    }

    /**
     * 在排隊的外掛程式碼內，或它結束後仍持有獨占的期間取得該位置，並把目前區域換過去。
     *
     * @return 目前不可以存取別的區域，或現在不能等待時回傳 false
     * @throws CrossRegionConflictException 對方無法先做完
     */
    public static boolean claim(final ServerLevel world, final int chunkX, final int chunkZ) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = acquire(world, chunkX, chunkZ, true);
        if (region == null) {
            return false;
        }
        if (region != TickRegionScheduler.getCurrentRegion()) {
            TickRegionScheduler.lightcone$switchRegion(region, null);
        }
        return true;
    }

    public static boolean claim(final Entity entity) {
        if (!mayClaim()) {
            return false;
        }
        if (entity.handoff != null) {
            // 移動途中不屬於任何區域，記錄的位置停在出發點，照位置取得不到真正在處理它的執行緒
            final PluginContext context = PluginContext.current();
            if (context.areaLocks != 0) {
                return false;
            }
            touch(context, null);
        }
        ChunkPos last = null;
        while (entity.level() instanceof final ServerLevel world) {
            final ChunkPos pos = entity.chunkPosition();
            if (!claim(world, pos.x(), pos.z())) {
                return false;
            }
            // 位置沒變卻不屬於任何區域：正在傳送或還沒加入世界。其他執行緒都停著，所以可以存取
            if (TickThread.isTickThreadFor(entity) || pos.equals(last)) {
                return true;
            }
            last = pos;
        }
        return false;
    }

    /** 範圍可能跨越多個區域：全部取得，但只有全部屬於同一個區域時才換過去。 */
    public static boolean claim(final ServerLevel world, final int fromChunkX, final int fromChunkZ, final int toChunkX, final int toChunkZ) {
        if (!mayClaim()) {
            return false;
        }
        final int shift = world.regioniser.sectionChunkShift;
        if ((1L + (toChunkX >> shift) - (fromChunkX >> shift)) * (1L + (toChunkZ >> shift) - (fromChunkZ >> shift)) > MAX_WALKED_SECTIONS) {
            return claimExisting(world, fromChunkX >> shift, fromChunkZ >> shift, toChunkX >> shift, toChunkZ >> shift);
        }
        ThreadedRegion<TickRegionData, TickRegionSectionData> single = null;
        boolean several = false;
        for (int z = fromChunkZ >> shift; z <= toChunkZ >> shift; ++z) {
            for (int x = fromChunkX >> shift; x <= toChunkX >> shift; ++x) {
                final ThreadedRegion<TickRegionData, TickRegionSectionData> region = acquire(world, x << shift, z << shift, true);
                if (region == null) {
                    return false;
                }
                several |= single != null && single != region;
                single = region;
            }
        }
        if (!several && single != TickRegionScheduler.getCurrentRegion()) {
            TickRegionScheduler.lightcone$switchRegion(single, null);
        }
        return true;
    }

    /**
     * 範圍很大時只取得已經存在的區域，成本和世界裡的區域有關，和範圍的面積無關。沒有區域的位置沒有已載入的區塊，不必取得；
     * 替它們逐一建立參照的話，外掛查幾千格就會有幾萬個，歸還時要全部合併。
     */
    private static boolean claimExisting(final ServerLevel world, final int fromX, final int fromZ, final int toX, final int toZ) {
        final ThreadedRegionizer<TickRegionData, TickRegionSectionData> regioniser = world.regioniser;
        final int shift = regioniser.sectionChunkShift;
        for (int round = 0; round < MAX_ROUNDS; ++round) {
            final PluginContext context = PluginContext.current();
            final int waits = context.waits;
            final boolean stopped = context.retained;
            final List<ThreadedRegion<TickRegionData, TickRegionSectionData>> regions = new ArrayList<>();
            regioniser.computeForAllRegions(regions::add);
            ThreadedRegion<TickRegionData, TickRegionSectionData> single = null;
            boolean several = false;
            for (final ThreadedRegion<TickRegionData, TickRegionSectionData> region : regions) {
                for (final long section : region.getOwnedSections().toLongArray()) {
                    final int x = CoordinateUtils.getChunkX(section);
                    final int z = CoordinateUtils.getChunkZ(section);
                    if (x < fromX || x > toX || z < fromZ || z > toZ) {
                        continue;
                    }
                    final ThreadedRegion<TickRegionData, TickRegionSectionData> held = acquire(world, x << shift, z << shift, false);
                    if (held != null) {
                        several |= single != null && single != held;
                        single = held;
                    } else if (context.areaLocks != 0) {
                        return false;
                    }
                    break;
                }
            }
            // 等待期間別人可能前進過，區域會合併或分開。停住之後整輪都沒有變才算數
            if (waits == context.waits && stopped == context.retained) {
                if (!several && single != null && single != TickRegionScheduler.getCurrentRegion()) {
                    TickRegionScheduler.lightcone$switchRegion(single, null);
                }
                return true;
            }
        }
        return false;
    }

    /** 外掛讀取區塊之前呼叫。只取得，不換目前區域；沒有區域的位置不會有已載入的區塊，不必取得。 */
    public static void beforeRead(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (PluginTiers.isActive() && PluginContext.inPluginCode()) {
            acquire(world, chunkX, chunkZ, false);
        }
    }

    /**
     * 已經可以存取別的區域時和 {@link #claim} 相同。標示支援的外掛等不到時只回傳 {@code false}，不丟出它沒看過的例外。
     */
    public static boolean reach(final ServerLevel world, final int chunkX, final int chunkZ) {
        return mayClaim() && NativeAccess.attempt(PluginContext.current(), () -> claim(world, chunkX, chunkZ));
    }

    /**
     * 停住該位置的區域，之後可以讀取。不換目前區域；沒有區域時不必停，也不建立參照。
     *
     * @return 現在不能等待別的區域時回傳 {@code false}
     * @throws CrossRegionConflictException 對方無法先做完，而且不是標示支援的外掛要求的
     */
    public static boolean hold(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!mayClaim()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        return NativeAccess.attempt(context, () -> acquire(world, chunkX, chunkZ, false) != null || context.areaLocks == 0);
    }

    /** 等待期間別人前進過幾次。前後不同時，先前讀到的其他區域的狀態都可能已經改變。 */
    public static int waits() {
        return Thread.currentThread() instanceof final TickThread thread ? thread.lightcone$plugins.waits : 0;
    }

    /** 外掛要同步載入的區塊不屬於目前區域時，必須透過 {@link #visit} 執行。 */
    public static boolean mustVisit(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!PluginTiers.isActive()) {
            return false;
        }
        return PluginContext.inPluginCode()
            ? TickRegionScheduler.getCurrentRegion() == null || !TickThread.isTickThreadFor(world, chunkX, chunkZ)
            : NativeAccess.mustVisit(world, chunkX, chunkZ);
    }

    /** 把目前區域換到該位置執行一段工作，做完換回來。 */
    public static <T> T visit(final ServerLevel world, final int chunkX, final int chunkZ, final Supplier<T> work) {
        if (!PluginContext.inPluginCode()) {
            return NativeAccess.perform(() -> visitNow(world, chunkX, chunkZ, work));
        }
        return visitNow(world, chunkX, chunkZ, work);
    }

    private static <T> T visitNow(final ServerLevel world, final int chunkX, final int chunkZ, final Supplier<T> work) {
        final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (!claim(world, chunkX, chunkZ)) {
            throw new IllegalStateException("現在不能取得別的區域：" + world.dimension().identifier() + " " + chunkX + "," + chunkZ);
        }
        try {
            return work.get();
        } finally {
            TickRegionScheduler.lightcone$switchRegion(region, worldData);
        }
    }

    /**
     * 宣告要存取 {@code target}，獨占保留到工作單位結束。先前可能曾因為卡在鎖上而讓別的執行緒前進過，這時已經讀到的狀態
     * 都可能過期：記下來讓核心重新比對，呼叫的一方也要重新確認對象還在。
     */
    static void touch(final PluginContext context, final Object target) {
        final boolean overtaken = PluginCalls.GATE.touchForeign(target);
        context.retained = true;
        if (overtaken) {
            ++context.waits;
            PluginCalls.reportOvertaken(context.plugin);
        }
    }

    /**
     * 其他區域還停著時，由核心換到該位置做完一段工作。正在執行標示支援的外掛時也可以：不允許的是它自己存取，而且獨占
     * 早就取得了，不會再等待。沒有獨占時不做任何事。
     */
    static void visitHeld(final ServerLevel world, final int chunkX, final int chunkZ, final Runnable work) {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof final TickThread thread)) {
            return;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (!context.retained || context.areaLocks != 0) {
            return;
        }
        final boolean suspended = context.suspended;
        context.suspended = false;
        try {
            visitNow(world, chunkX, chunkZ, () -> {
                work.run();
                return null;
            });
        } finally {
            context.suspended = suspended;
        }
    }

    /** 目前可以取得別的區域：在排隊的外掛程式碼內，或它結束後仍持有獨占的期間。 */
    public static boolean mayClaim() {
        return Thread.currentThread() instanceof TickThread thread
            && (thread.lightcone$plugins.lent && !thread.lightcone$plugins.gaveUp
                || !thread.lightcone$plugins.suspended && (thread.lightcone$plugins.depth != 0 || thread.lightcone$plugins.retained));
    }

    private static ThreadedRegion<TickRegionData, TickRegionSectionData> acquire(
        final ServerLevel world, final int chunkX, final int chunkZ, final boolean create
    ) {
        if (!mayClaim()) {
            return null;
        }
        final PluginContext context = PluginContext.current();
        final ThreadedRegionizer<TickRegionData, TickRegionSectionData> regioniser = world.regioniser;
        long deadline = 0L;
        while (true) {
            final ThreadedRegion<TickRegionData, TickRegionSectionData> region = regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
            if (region != null && region == context.home) {
                if (context.areaLocks == 0) {
                    PluginCalls.GATE.checkOwned();
                }
                if (create && context.retained) {
                    context.latest.put(world, region);
                }
                return region;
            }
            if (region == null && !create || context.areaLocks != 0) {
                return null;
            }
            touch(context, region);
            if (region != regioniser.getRegionAtUnsynchronised(chunkX, chunkZ)) {
                continue;
            }
            if (region == null) {
                final long key = CoordinateUtils.getChunkKey(chunkX, chunkZ);
                RegionReferences.add(world, key);
                context.references.add(new PluginContext.Reference(world, key));
                continue;
            }
            final ThreadedRegionizer.Borrow result = regioniser.lightcone$tryBorrow(region);
            if (result == ThreadedRegionizer.Borrow.TAKEN) {
                context.borrowed.add(region);
            }
            if (result != ThreadedRegionizer.Borrow.RETRY) {
                if (create) {
                    context.latest.put(world, region);
                }
                return region;
            }
            // 背景執行緒還在處理這個位置的外圍區塊，或區域剛好被合併掉
            final long now = System.nanoTime();
            if (deadline == 0L) {
                deadline = now + (context.lent && context.depth == 0 ? NativeAccess.WAIT_LIMIT_NANOS : REGION_WAIT_NANOS);
            } else if (now - deadline > 0L) {
                if (context.lent && context.depth == 0) {
                    throw new CrossRegionConflictException(context.plugin, "等不到區域可以存取：" + region);
                }
                throw new IllegalStateException("等不到區域可以存取：" + region);
            }
            LockSupport.parkNanos(50_000L);
        }
    }
}
