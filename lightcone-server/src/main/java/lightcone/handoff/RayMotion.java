package lightcone.handoff;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 投射物的移動：沿著射線找方塊與實體，沿途沒載入的區塊會先載入。
 *
 * <p>每個區塊各自搜尋實體，最近的命中一定在最先出現命中的那個區塊，所以找到就可以停。
 */
public final class RayMotion extends Motion {

    /** 每個 tick 移動不超過這個距離時，會碰到的區塊一定已載入而且屬於同一個區域。 */
    private static final double ALWAYS_LOCAL = 16.0;

    public enum Entities {
        /** 只取最近的一個。 */
        NEAREST,
        /** 同一段裡的全部，給箭使用。 */
        ALL,
        NONE
    }

    /** {@code entities} 是空的時候看 {@code block}，它可能是沒有命中。 */
    public record Result(Vec3 from, Vec3 to, Vec3 position, BlockHitResult block, List<EntityHitResult> entities) {
        public HitResult hit() {
            return this.entities.isEmpty() ? this.block : this.entities.getFirst();
        }
    }

    private final Entity source;
    private final RayWalk walk;
    private final ClipContext context;
    private final Predicate<Entity> matching;
    private final Entities mode;
    private final float margin;
    private final Consumer<Result> end;
    private int chunksLeft = HandoffConfig.MAX_CHUNKS_PER_MOVE;
    private Result result;

    private RayMotion(final Entity source, final Vec3 from, final Vec3 to, final ClipContext.Block clip,
                      final Predicate<Entity> matching, final Entities mode, final Consumer<Result> end) {
        this.source = source;
        this.walk = new RayWalk(from, to);
        this.context = new ClipContext(from, to, clip, ClipContext.Fluid.NONE, source);
        this.matching = matching;
        this.mode = mode;
        this.margin = ProjectileUtil.computeMargin(source);
        this.end = end;
    }

    /** 這個 tick 的移動是否必須照原本的方式停在邊界。 */
    public static boolean mustStop(final Entity source, final Vec3 movement) {
        if (HandoffConfig.ENABLED && isLong(movement) && canLeave(source) && !source.noPhysics) {
            return false;
        }
        return !TickThread.isTickThreadFor(source.level(), source.position(), movement, 1);
    }

    static boolean isLong(final Vec3 movement) {
        return Math.abs(movement.x) > ALWAYS_LOCAL || Math.abs(movement.z) > ALWAYS_LOCAL;
    }

    static boolean canLeave(final Entity entity) {
        return !entity.isPassenger() && !entity.moonrise$hasAnyPlayerPassengers();
    }

    /**
     * 路徑會離開目前的區域，或經過沒載入的區塊時，接手剩下的移動。
     *
     * @param end 移動完之後要做的事，會在終點所在的區域執行，也可能在這次呼叫裡直接執行
     * @return true 表示已經接手，呼叫端必須立刻結束
     */
    public static boolean start(final Entity source, final Vec3 from, final Vec3 to, final ClipContext.Block clip,
                                final Predicate<Entity> matching, final Entities mode, final Consumer<Result> end) {
        final Vec3 movement = to.subtract(from);
        if (!HandoffConfig.ENABLED || !isLong(movement) || !canLeave(source) || !(source.level() instanceof final ServerLevel world)
            || isLocal(world, from, to, movement)) {
            return false;
        }
        resume(source, from, to, clip, matching, mode, end);
        return true;
    }

    /** 和 {@link #start} 相同，但不論路徑多短都由這裡處理。用在抵達之後還有剩下的路。 */
    public static void resume(final Entity source, final Vec3 from, final Vec3 to, final ClipContext.Block clip,
                              final Predicate<Entity> matching, final Entities mode, final Consumer<Result> end) {
        final RayMotion motion = new RayMotion(source, from, to, clip, matching, mode, end);
        if (!motion.finishLocally((ServerLevel)source.level(), source)) {
            source.pendingMotion = motion;
        }
    }

    private static boolean isLocal(final ServerLevel world, final Vec3 from, final Vec3 to, final Vec3 movement) {
        if (!TickThread.isTickThreadFor(world, from, movement, 1)) {
            return false;
        }
        final RayWalk walk = new RayWalk(from, to);
        for (int i = 0; i < HandoffConfig.MAX_CHUNKS_PER_MOVE; ++i) {
            if (loaded(world, walk.chunkX(), walk.chunkZ()) == null) {
                return false;
            }
            walk.skipChunk();
            if (walk.finished()) {
                return loaded(world, CoordinateUtils.getChunkX(to), CoordinateUtils.getChunkZ(to)) != null;
            }
        }
        return false;
    }

    @Override
    boolean advance(final ServerLevel world) {
        while (this.result == null) {
            if (this.walk.finished()) {
                this.result = this.blockResult(world, this.walk.miss());
                break;
            }
            final int chunkX = this.walk.chunkX();
            final int chunkZ = this.walk.chunkZ();
            if (!owns(world, chunkX, chunkZ)) {
                return false;
            }
            final LevelChunk chunk = loaded(world, chunkX, chunkZ);
            if (chunk == null) {
                return false;
            }
            if (--this.chunksLeft < 0) {
                final Vec3 position = this.walk.position();
                this.result = new Result(this.walk.from, position, position, BlockHitResult.miss(position, Direction.UP, BlockPos.containing(position)), List.of());
                break;
            }
            this.walkChunk(world, chunk);
        }
        return true;
    }

    private void walkChunk(final ServerLevel world, final LevelChunk chunk) {
        final Vec3 from = this.walk.from;
        final Vec3 enter = this.walk.position();
        final BlockHitResult hit = this.walk.walkChunk(world, chunk, this.context);
        final WorldBorder border = world.getWorldBorder();
        BlockHitResult block = hit;
        if (block == null && !this.walk.finished() && border.isWithinBounds(from) && !border.isWithinBounds(this.walk.position())) {
            block = this.walk.miss(); // 後面都在世界邊界外
        }
        if (block != null) {
            block = this.blockResult(world, block).block();
        }
        final Vec3 exit = block != null ? block.getLocation() : this.walk.position();
        final List<EntityHitResult> entities = this.findEntities(world, enter, exit, block != null ? exit : this.walk.to);
        if (!entities.isEmpty()) {
            this.result = new Result(from, this.walk.to, entities.getFirst().getLocation(), block != null ? block : this.walk.miss(), entities);
        } else if (block != null) {
            this.result = new Result(from, this.walk.to, exit, block, List.of());
        }
    }

    // 和 CollisionGetter#clipIncludingBorder 相同
    private Result blockResult(final ServerLevel world, final BlockHitResult hit) {
        final Vec3 from = this.walk.from;
        final Vec3 location = hit.getLocation();
        final WorldBorder border = world.getWorldBorder();
        if (border.isWithinBounds(from) && !border.isWithinBounds(location)) {
            final Vec3 delta = location.subtract(from);
            final Vec3 clamped = border.clampVec3ToBound(location);
            final BlockHitResult result = new BlockHitResult(clamped, Direction.getApproximateNearest(delta.x, delta.y, delta.z), BlockPos.containing(clamped), false, true);
            return new Result(from, this.walk.to, clamped, result, List.of());
        }
        return new Result(from, this.walk.to, location, hit, List.of());
    }

    private List<EntityHitResult> findEntities(final ServerLevel world, final Vec3 enter, final Vec3 exit, final Vec3 to) {
        if (this.mode == Entities.NONE) {
            return List.of();
        }
        final Vec3 from = this.walk.from;
        final AABB area = new AABB(enter, exit).inflate(1.0);
        final Collection<EntityHitResult> found;
        if (this.mode == Entities.ALL) {
            found = ProjectileUtil.getManyEntityHitResult(world, this.source, from, to, area, this.matching, false, false);
        } else {
            final EntityHitResult nearest = ProjectileUtil.getEntityHitResult(world, this.source, from, to, area, this.matching, this.margin);
            found = nearest == null ? List.of() : List.of(nearest);
        }
        // 命中點在下一個區塊的留到下一段，前面可能還有方塊擋住
        final double limit = from.distanceToSqr(exit) + 1.0E-7;
        final List<EntityHitResult> hits = new ArrayList<>(found.size());
        for (final EntityHitResult hit : found) {
            if (from.distanceToSqr(hit.getLocation()) <= limit) {
                hits.add(hit);
            }
        }
        hits.sort(java.util.Comparator.comparingDouble(hit -> from.distanceToSqr(hit.getEntity().position())));
        return hits;
    }

    @Override
    int chunkX() {
        return this.walk.chunkX();
    }

    @Override
    int chunkZ() {
        return this.walk.chunkZ();
    }

    @Override
    int upcoming(final long[] into) {
        final RayWalk ahead = this.walk.copy();
        int count = 0;
        while (count < into.length && !ahead.finished()) {
            into[count++] = CoordinateUtils.getChunkKey(ahead.chunkX(), ahead.chunkZ());
            ahead.skipChunk();
        }
        return count;
    }

    @Override
    Vec3 destination() {
        return this.result.position();
    }

    @Override
    boolean beforeDeparture(final Entity entity) {
        entity.applyEffectsBeforeHandoff(this.walk.from, this.walk.to);
        // 出發點旁邊就是傳送門時，讓它照常進入傳送門
        return !entity.isRemoved() && !(entity.portalProcess != null && entity.portalProcess.isInsidePortalThisTick());
    }

    @Override
    void finish(final Entity entity) {
        Result result = this.result;
        for (final EntityHitResult hit : result.entities()) {
            if (!TickThread.isTickThreadFor(hit.getEntity())) {
                // 落點的區塊被卸載又重新載入過，命中的實體已經不在這裡
                result = new Result(result.from(), result.to(), result.position(),
                    BlockHitResult.miss(result.position(), Direction.UP, BlockPos.containing(result.position())), List.of());
                break;
            }
        }
        this.end.accept(result);
    }
}
