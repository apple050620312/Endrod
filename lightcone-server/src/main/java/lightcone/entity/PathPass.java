package lightcone.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import lightcone.parallel.ParallelRegion;
import lightcone.parallel.WorkKind;
import lightcone.schedule.RegionHelpers;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.behavior.PositionTracker;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 一個區域的尋路預先計算。
 *
 * <p>生物在自己的 tick 結束時登記「下一個 tick 很可能要尋路」。下一個 tick 處理實體之前，用閒置的執行緒平行
 * 算好；輪到生物時，事件、亂數與判斷都照原本的順序執行，只有搜尋那一步在輸入完全相同時直接採用結果。
 */
public final class PathPass {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 少於這麼多條輔助執行緒時，猜錯而浪費的計算可能比省下的多。 */
    private static final int MIN_HELPERS = 2;
    private static final double SAVED_SHARE = 0.7;
    private static final double BENEFIT_WEIGHT = 1.0 / 8;
    private static final int PAUSE_TICKS = 100;

    private static final AtomicLong BATCH_IDS = new AtomicLong();
    private static volatile @Nullable Throwable failure;
    private static volatile boolean failureReported;

    private static final ThreadLocal<PathRequest.Worker> WORKER = ThreadLocal.withInitial(PathRequest.Worker::new);

    /** 外掛的子類別可能覆寫任何方法，也可能丟出例外，所以預先計算完全不碰它們。 */
    private static final ClassValue<Boolean> VANILLA = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return type.getName().startsWith("net.minecraft.") && type.getClassLoader() == Mob.class.getClassLoader();
        }
    };

    private static final ClassValue<Boolean> PLAIN_WALKER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return VANILLA.get(type)
                && inherits(type, "onPathfindingStart") && inherits(type, "onPathfindingDone")
                && inherits(type, "canStandOnFluid", net.minecraft.world.level.material.FluidState.class)
                && inherits(type, "getPathfindingMalus", PathType.class);
        }
    };

    private final ParallelRegion region;
    private final WorkKind kind = new WorkKind("尋路", 100_000.0);
    /** {@link MeleeAttackGoal} 或是用記憶決定目的地的 {@link Mob}。 */
    private List<Object> expected = new ArrayList<>();
    private List<Object> current = new ArrayList<>();
    private final List<PathNavigation> navigations = new ArrayList<>();
    private final List<PathRequest> requests = new ArrayList<>();

    /** 每批「省下的時間減去準備與等待的時間」的移動平均。 */
    private double benefit;
    private long spent;
    private long saved;
    /** 划不來時，還要跳過幾個 tick 才再試。 */
    private int pause;

    public PathPass(final Object owner) {
        this.region = new ParallelRegion(owner);
    }

    public static boolean isEnabled() {
        return EntitySwitches.pathfinding && RegionHelpers.isEnabled();
    }

    static boolean isPlainWalker(final Mob mob) {
        return PLAIN_WALKER.get(mob.getClass());
    }

    private static boolean inherits(final Class<?> type, final String name, final Class<?>... parameters) {
        try {
            final Class<?> declaring = type.getMethod(name, parameters).getDeclaringClass();
            return declaring == Mob.class || declaring == LivingEntity.class;
        } catch (final NoSuchMethodException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** 近戰目標在下一個 tick 可能重新尋路。 */
    public static void expect(final MeleeAttackGoal goal, final Mob mob) {
        if (isPredictable(mob)) {
            ((ServerLevel)mob.level()).getCurrentWorldData().lightcone$paths.expected.add(goal);
        }
    }

    /** 乘坐時會詢問坐騎，坐騎可能是外掛的類別。 */
    public static boolean isPredictable(final Mob mob) {
        return isPlainWalker(mob) && !mob.isPassenger();
    }

    public static boolean isVanilla(final Entity entity) {
        return isVanilla(entity.getClass());
    }

    static boolean isVanilla(final Class<?> type) {
        return VANILLA.get(type);
    }

    /** 生物已經有目的地、還沒有路徑，下一個 tick 會尋路。 */
    public static void expect(final ServerLevel level, final Mob mob) {
        level.getCurrentWorldData().lightcone$paths.expected.add(mob);
    }

    /** 處理實體之前呼叫，必須和 {@link #end()} 成對。 */
    public void begin(final ServerLevel level) {
        final List<Object> candidates = this.expected;
        this.expected = this.current;
        this.current = candidates;
        if (this.pause > 0) {
            --this.pause;
            return;
        }
        if (candidates.isEmpty() || !isEnabled() || RegionHelpers.available() < MIN_HELPERS || !RegionHelpers.isWorthwhile(this.kind, candidates.size())
            || level.getServer().debugSubscribers().hasAnySubscriberFor(net.minecraft.util.debug.DebugSubscriptions.ENTITY_PATHS)) {
            return;
        }
        final long start = System.nanoTime();
        for (final Object candidate : candidates) {
            // 這裡不在單一實體的保護範圍內。出錯就當成沒有預先計算，讓它在原本的時機發生，由原本的流程處理。
            try {
                if (candidate instanceof final MeleeAttackGoal goal) {
                    goal.lightcone$predict(this, level);
                } else {
                    this.predictWalkTarget(level, (Mob)candidate);
                }
            } catch (final Throwable ex) {
                failure = ex;
            }
        }
        if (!RegionHelpers.isWorthwhile(this.kind, this.requests.size())) {
            this.spent = System.nanoTime() - start;
            reportFailure();
            return; // 沒有計算的要求不會被採用
        }
        final long batchId = BATCH_IDS.incrementAndGet();
        RegionHelpers.compute(this.region, this.kind, this.requests.size(), i -> {
            try {
                final PathRequest.Worker worker = WORKER.get();
                worker.begin(batchId);
                this.requests.get(i).compute(worker);
            } catch (final Throwable ex) {
                WORKER.remove(); // 搜尋器可能停在一半的狀態
                failure = ex;
            }
        });
        reportFailure();
        this.spent = System.nanoTime() - start;
    }

    /** 記錄檔可能被外掛攔截，所以由擁有區域的執行緒輸出，而且只輸出第一次；其餘由原本的流程回報。 */
    private static void reportFailure() {
        final Throwable ex = failure;
        if (ex == null) {
            return;
        }
        failure = null;
        if (!failureReported) {
            failureReported = true;
            LOGGER.warn("預先計算尋路時出錯，改在原本的時機計算；之後的同類錯誤不再列出", ex);
        }
    }

    public void end() {
        if (this.spent != 0L) {
            // 另一條執行緒量到的時間通常比較長，只算一部分，寧可少做。
            this.benefit += (this.saved * SAVED_SHARE - this.spent - this.benefit) * BENEFIT_WEIGHT;
            if (this.benefit < 0.0) {
                this.benefit = 0.0;
                this.pause = PAUSE_TICKS;
            }
            this.spent = 0L;
            this.saved = 0L;
        }
        this.current.clear();
        for (final PathNavigation navigation : this.navigations) {
            navigation.lightcone$request = null;
        }
        this.navigations.clear();
        this.requests.clear();
    }

    /** 上一個 tick 之後，實體可能已經移除、換世界或屬於別的區域。 */
    public static boolean isHere(final ServerLevel level, final Mob mob) {
        return !mob.isRemoved() && mob.level() == level && TickThread.isTickThreadFor(mob);
    }

    /** {@link Mob#getTarget()} 會清掉已經失效的目標；遇到這種情況就不碰，讓它在原本的時機發生。 */
    public static boolean hasStaleTarget(final Mob mob) {
        final LivingEntity target = mob.getTargetRaw();
        return target != null && (target.isRemoved() || !TickThread.isTickThreadFor(target));
    }

    private void predictWalkTarget(final ServerLevel level, final Mob mob) {
        if (!isPredictable(mob) || !isHere(level, mob) || !mob.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET) || mob.getBrain().hasMemoryValue(MemoryModuleType.PATH)) {
            return;
        }
        final WalkTarget walkTarget = mob.getBrain().getMemory(MemoryModuleType.WALK_TARGET).get();
        final PositionTracker tracker = walkTarget.getTarget();
        if (tracker.getClass() != BlockPosTracker.class && !(tracker instanceof final EntityTracker entityTracker
            && tracker.getClass() == EntityTracker.class && isVanilla(entityTracker.getEntity()))) {
            return;
        }
        final BlockPos target = tracker.currentBlockPosition();
        if (target.distManhattan(mob.blockPosition()) > walkTarget.getCloseEnoughDist()) {
            this.predict(mob.getNavigation(), () -> mob.getNavigation().createPath(target, 0));
        }
    }

    /** 執行一次建立路徑的流程，到搜尋為止；中途就會結束的情況不會留下要求。 */
    public void predict(final PathNavigation navigation, final Runnable createPath) {
        if (navigation.getClass() != net.minecraft.world.entity.ai.navigation.GroundPathNavigation.class || navigation.lightcone$request != null) {
            return;
        }
        boolean completed = false;
        navigation.lightcone$predicting = true;
        try {
            createPath.run();
            completed = true;
        } finally {
            navigation.lightcone$predicting = false;
            if (!completed) {
                navigation.lightcone$request = null;
            }
        }
        if (navigation.lightcone$request != null) {
            this.navigations.add(navigation);
            this.requests.add(navigation.lightcone$request);
        }
    }

    public static @Nullable PathRequest request(
        final ServerLevel level, final Mob mob, final PathFinder finder, final Set<BlockPos> targets, final BlockPos from,
        final int radius, final float maxPathLength, final int reachRange, final float maxVisitedNodesMultiplier
    ) {
        return PathRequest.create(level, mob, finder, targets, from, radius, maxPathLength, reachRange, maxVisitedNodesMultiplier);
    }

    /** 路徑物件會在行走時改變，所以每個結果只用一次。 */
    public boolean isCurrent(
        final PathRequest request, final Mob mob, final PathFinder finder, final Set<BlockPos> targets, final BlockPos from,
        final int radius, final float maxPathLength, final int reachRange, final float maxVisitedNodesMultiplier
    ) {
        final boolean current = request.isCurrent(mob, finder, targets, from, radius, maxPathLength, reachRange, maxVisitedNodesMultiplier);
        if (current) {
            this.saved += request.nanos();
        }
        return current;
    }

    public static @Nullable Path path(final PathRequest request) {
        return request.path();
    }
}
