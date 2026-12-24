package lightcone.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

/**
 * 一次預先計算的地面尋路。
 *
 * <p>{@link #compute} 可能在輔助執行緒執行，只讀取方塊與下面記下的輸入。讀到無法保證不變的東西就放棄。
 * 真正需要路徑時，{@link #take} 逐項確認輸入與讀過的方塊都沒有改變才會交出結果。
 */
public final class PathRequest {

    private static final PathType[] PATH_TYPES = PathType.values();
    private static final Unpredictable UNPREDICTABLE = new Unpredictable();

    private final ServerLevel level;
    private final Mob mob;
    private final WalkNodeEvaluator evaluator;
    private final PathTypeCache sharedCache;
    private final Set<BlockPos> targets;
    private final BlockPos from;
    private final int radius;
    private final float maxPathLength;
    private final int reachRange;
    private final int maxVisitedNodes;
    private final float maxVisitedNodesMultiplier;

    private final double x;
    private final double y;
    private final double z;
    private final AABB box;
    private final boolean onGround;
    private final boolean inFluid;
    private final float maxUpStep;
    private final int maxFallDistance;
    private final int flags;
    private final float[] malus;

    private @Nullable Snapshot snapshot;
    private boolean computed;
    private long nanos;
    private @Nullable Path path;
    private LevelChunk[] chunks;
    private int[] blockChanges;

    private PathRequest(
        final ServerLevel level, final Mob mob, final WalkNodeEvaluator evaluator, final Snapshot snapshot, final Set<BlockPos> targets, final BlockPos from,
        final int radius, final float maxPathLength, final int reachRange, final int maxVisitedNodes, final float maxVisitedNodesMultiplier
    ) {
        this.level = level;
        this.mob = mob;
        this.evaluator = evaluator;
        this.sharedCache = level.getPathTypeCache();
        this.snapshot = snapshot;
        this.targets = targets;
        this.from = from;
        this.radius = radius;
        this.maxPathLength = maxPathLength;
        this.reachRange = reachRange;
        this.maxVisitedNodes = maxVisitedNodes;
        this.maxVisitedNodesMultiplier = maxVisitedNodesMultiplier;
        this.x = mob.getX();
        this.y = mob.getY();
        this.z = mob.getZ();
        this.box = mob.getBoundingBox();
        this.onGround = mob.onGround();
        this.inFluid = mob.isInFloatableFluid();
        // 屬性值是第一次讀取時才計算的，在這裡先讀過，輔助執行緒才不會寫入。
        this.maxUpStep = mob.maxUpStep();
        this.maxFallDistance = mob.getMaxFallDistance();
        this.flags = flags(evaluator);
        this.malus = new float[PATH_TYPES.length];
        for (int i = 0; i < PATH_TYPES.length; ++i) {
            this.malus[i] = mob.getPathfindingMalus(PATH_TYPES[i]);
        }
    }

    /** 由擁有區域的執行緒呼叫；回傳 {@code null} 代表不預先計算。 */
    static @Nullable PathRequest create(
        final ServerLevel level, final Mob mob, final PathFinder finder, final Set<BlockPos> targets, final BlockPos from,
        final int radius, final float maxPathLength, final int reachRange, final float maxVisitedNodesMultiplier
    ) {
        if (targets.size() != 1 || finder.getClass() != PathFinder.class || finder.nodeEvaluator.getClass() != WalkNodeEvaluator.class
            || !PathPass.isPredictable(mob) || PathPass.hasStaleTarget(mob) || nearBorder(level, mob)) {
            return null;
        }
        final int minX = from.getX() - radius >> 4;
        final int minZ = from.getZ() - radius >> 4;
        final int maxX = from.getX() + radius >> 4;
        final int maxZ = from.getZ() + radius >> 4;
        if ((long)(maxX - minX + 1) * (maxZ - minZ + 1) > Long.SIZE || !TickThread.isTickThreadFor(level, minX, minZ, maxX, maxZ)) {
            return null;
        }
        return new PathRequest(
            level, mob, (WalkNodeEvaluator)finder.nodeEvaluator, new Snapshot(level, from, radius), targets, from,
            radius, maxPathLength, reachRange, finder.lightcone$maxVisitedNodes(), maxVisitedNodesMultiplier
        );
    }

    void compute(final Worker worker) {
        final long start = System.nanoTime();
        final Snapshot snapshot = this.snapshot;
        this.snapshot = null;
        try {
            this.path = worker.find(this, snapshot);
        } catch (final Unpredictable ignored) {
            return;
        }
        final int count = Long.bitCount(snapshot.touched);
        this.chunks = new LevelChunk[count];
        this.blockChanges = new int[count];
        int at = 0;
        for (long bits = snapshot.touched; bits != 0L; bits &= bits - 1L) {
            final LevelChunk chunk = (LevelChunk)snapshot.chunkAt(Long.numberOfTrailingZeros(bits));
            this.chunks[at] = chunk;
            this.blockChanges[at++] = chunk.lightcone$blockChanges;
        }
        this.nanos = System.nanoTime() - start;
        this.computed = true;
    }

    /** 回傳 {@code true} 代表現在搜尋會得到 {@link #path()}。 */
    boolean isCurrent(
        final Mob mob, final PathFinder finder, final Set<BlockPos> targets, final BlockPos from,
        final int radius, final float maxPathLength, final int reachRange, final float maxVisitedNodesMultiplier
    ) {
        if (!this.computed || mob != this.mob || mob.isPassenger() || finder.nodeEvaluator != this.evaluator || radius != this.radius || maxPathLength != this.maxPathLength || reachRange != this.reachRange
            || maxVisitedNodesMultiplier != this.maxVisitedNodesMultiplier || finder.lightcone$maxVisitedNodes() != this.maxVisitedNodes
            || !from.equals(this.from) || !targets.equals(this.targets)) {
            return false;
        }
        if (mob.getX() != this.x || mob.getY() != this.y || mob.getZ() != this.z || !mob.getBoundingBox().equals(this.box)
            || mob.onGround() != this.onGround || mob.isInFloatableFluid() != this.inFluid
            || PathPass.hasStaleTarget(mob) || mob.maxUpStep() != this.maxUpStep || mob.getMaxFallDistance() != this.maxFallDistance
            || flags(this.evaluator) != this.flags || nearBorder(this.level, mob)) {
            return false;
        }
        for (int i = 0; i < PATH_TYPES.length; ++i) {
            if (mob.getPathfindingMalus(PATH_TYPES[i]) != this.malus[i]) {
                return false;
            }
        }
        // 讀過的區塊在計算時都已經載入，期間不會再出現「還沒載入」的快取項目。
        if (this.level.getPathTypeCache() != this.sharedCache) {
            return false;
        }
        for (int i = 0; i < this.chunks.length; ++i) {
            final LevelChunk chunk = this.chunks[i];
            if (chunk.lightcone$blockChanges != this.blockChanges[i]
                || this.level.getChunkSource().getChunkNow(chunk.getPos().x(), chunk.getPos().z()) != chunk) {
                return false;
            }
        }
        return true;
    }

    /** 計算花了多久，也就是採用時大約省下的時間。 */
    long nanos() {
        return this.nanos;
    }

    @Nullable Path path() {
        return this.path;
    }

    private static int flags(final WalkNodeEvaluator evaluator) {
        return (evaluator.canPassDoors() ? 1 : 0) | (evaluator.canOpenDoors() ? 2 : 0) | (evaluator.canFloat() ? 4 : 0) | (evaluator.canWalkOverFences() ? 8 : 0);
    }

    /** 靠近世界邊界時，搜尋會讀取邊界，而邊界可能正在移動。 */
    private static boolean nearBorder(final ServerLevel level, final Mob mob) {
        return level.getWorldBorder().getDistanceToBorder(mob) < 2.0 * Math.max(mob.getBbWidth(), 1.0) + 1.0;
    }

    /** 一條輔助執行緒的搜尋器。 */
    static final class Worker {

        private final Evaluator evaluator = new Evaluator();
        private final PathFinder finder = new PathFinder(this.evaluator, 0);
        private LocalCache cache;
        private long batchId;

        /** 換一批時丟掉自己的快取；同一批期間方塊不會改變。 */
        void begin(final long batchId) {
            if (this.batchId != batchId) {
                this.batchId = batchId;
                this.cache = new LocalCache();
            }
        }

        private @Nullable Path find(final PathRequest request, final Snapshot snapshot) {
            final Evaluator evaluator = this.evaluator;
            evaluator.setCanPassDoors((request.flags & 1) != 0);
            evaluator.setCanOpenDoors((request.flags & 2) != 0);
            evaluator.setCanFloat((request.flags & 4) != 0);
            evaluator.setCanWalkOverFences((request.flags & 8) != 0);
            evaluator.maxFallDistance = request.maxFallDistance;
            this.cache.shared = request.sharedCache;
            snapshot.cache = this.cache;
            this.finder.setMaxVisitedNodes(request.maxVisitedNodes);
            boolean done = false;
            try {
                final Path path = this.finder.findPath(
                    snapshot, request.mob, request.targets, request.maxPathLength, request.reachRange, request.maxVisitedNodesMultiplier
                );
                done = true;
                return path;
            } finally {
                this.cache.shared = null;
                if (!done) {
                    evaluator.done();
                }
            }
        }
    }

    /** 讀取生物的目標會檢查區域擁有權，輔助執行緒不能做，所以改用事先讀好的值。 */
    private static final class Evaluator extends WalkNodeEvaluator {

        private int maxFallDistance;

        @Override
        protected int lightcone$maxFallDistance() {
            return this.maxFallDistance;
        }
    }

    /** 先讀區域共用的快取，沒有才計算，並且只存在自己這裡。 */
    private static final class LocalCache extends PathTypeCache {

        private PathTypeCache shared;

        @Override
        public PathType getOrCompute(final BlockGetter level, final BlockPos pos) {
            ((Snapshot)level).touch(pos); // 從快取讀到的類型也取決於這個區塊的方塊
            if (this.shared.lightcone$isUnloaded(pos)) {
                throw UNPREDICTABLE; // 這一格之後可能被別的項目擠掉，再讀就不是同一個值
            }
            final PathType known = this.shared.lightcone$peek(pos);
            return known != null ? known : super.getOrCompute(level, pos);
        }
    }

    /** 尋路範圍的方塊，記下讀過哪些區塊。 */
    public static final class Snapshot extends PathNavigationRegion {

        private long touched;
        private PathTypeCache cache;

        private Snapshot(final ServerLevel level, final BlockPos from, final int radius) {
            super(level, from.offset(-radius, -radius, -radius), from.offset(radius, radius, radius));
        }

        public PathTypeCache cache() {
            return this.cache;
        }

        private ChunkAccess chunkAt(final int index) {
            final int sizeX = this.chunks.length;
            return this.chunks[index % sizeX][index / sizeX];
        }

        private LevelChunk touch(final BlockPos pos) {
            final int x = (pos.getX() >> 4) - this.centerX;
            final int z = (pos.getZ() >> 4) - this.centerZ;
            if (x < 0 || x >= this.chunks.length || z < 0 || z >= this.chunks[x].length || !(this.chunks[x][z] instanceof final LevelChunk chunk)) {
                throw UNPREDICTABLE;
            }
            this.touched |= 1L << z * this.chunks.length + x;
            return chunk;
        }

        @Override
        public BlockState getBlockState(final BlockPos pos) {
            final BlockState state = this.isOutsideBuildHeight(pos) ? super.getBlockState(pos) : this.touch(pos).getBlockState(pos);
            if (state.getBlock().hasDynamicShape()) {
                throw UNPREDICTABLE; // 形狀取決於方塊實體或生物的其他狀態
            }
            return state;
        }

        @Override
        public BlockState getBlockStateIfLoaded(final BlockPos pos) {
            return this.touch(pos).getBlockState(pos);
        }

        @Override
        public FluidState getFluidState(final BlockPos pos) {
            return this.isOutsideBuildHeight(pos) ? super.getFluidState(pos) : this.touch(pos).getFluidState(pos);
        }

        @Override
        public FluidState getFluidIfLoaded(final BlockPos pos) {
            return this.touch(pos).getFluidState(pos);
        }

        @Override
        public BlockGetter getChunkForCollisions(final int chunkX, final int chunkZ) {
            return this;
        }

        @Override
        public @Nullable BlockEntity getBlockEntity(final BlockPos pos) {
            throw UNPREDICTABLE;
        }
    }

    private static final class Unpredictable extends RuntimeException {
        private Unpredictable() {
            super(null, null, false, false);
        }
    }
}
