package lightcone.handoff;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import java.util.ArrayList;
import java.util.List;
import lightcone.region.RegionWalls;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * 以碰撞箱移動的實體（{@link Entity#move}）。
 *
 * <p>和原本一樣先走 Y、再走較長的水平軸、最後走較短的。沿途沒載入的區塊視為沒有碰撞，不會載入，
 * 只有終點需要載入。每一段都用整段位移計算碰撞，結果和一次算完相同。世界邊界和區塊有沒有載入無關，
 * 每個軸開始時就先限制好能走多遠。
 */
public final class BoxMotion extends Motion {

    private final Entity entity;
    /** 呼叫 {@link Entity#move} 時的參數；{@code wanted} 是套用減速方塊之後的位移。 */
    private final Vec3 delta;
    private final Vec3 wanted;
    private final double moveY;
    /** 移動當下是否不受碰撞影響。惱鬼只在自己的 tick 期間如此，出發時已經還原。 */
    private final boolean passesWalls;
    private Vec3 from;
    private final boolean xFirst;
    private final @Nullable Runnable afterMove;

    /** 這次移動會碰到世界邊界時，世界邊界的碰撞形狀。 */
    private @Nullable VoxelShape border;
    /** 目前這個軸開始時的碰撞箱。 */
    private AABB box;
    /** 0、1 是兩個水平軸，2 表示走完。 */
    private int phase;
    private double moveX;
    private double moveZ;
    /** 目前這個軸在世界邊界以內能走多遠。 */
    private double reach;
    /** 目前這個軸下一個要檢查的區塊座標。 */
    private int next;
    private int last;
    private boolean started;

    private BoxMotion(final Entity entity, final Vec3 delta, final Vec3 wanted, final double moveY, final @Nullable Runnable afterMove) {
        this.entity = entity;
        this.delta = delta;
        this.wanted = wanted;
        this.moveY = moveY;
        this.passesWalls = entity.noPhysics;
        this.xFirst = Math.abs(wanted.x) >= Math.abs(wanted.z);
        this.afterMove = afterMove;
        this.startFromEntity();
    }

    private void startFromEntity() {
        final AABB start = this.entity.getBoundingBox();
        this.from = this.entity.position();
        this.box = start.move(0.0, this.moveY, 0.0);
        // 和 CollisionUtil#getCollisionsForBlocksOrWorldBorder 相同，必須用整段移動的範圍判斷
        final WorldBorder border = this.entity.level().getWorldBorder();
        final AABB swept = start.expandTowards(this.wanted);
        this.border = CollisionUtil.isCollidingWithBorder(border, swept) && border.isInsideCloseToBorder(this.entity, swept) ? border.getCollisionShape() : null;
    }

    /** 這次移動會不會離開目前的區域。 */
    public static boolean leaves(final Entity entity, final Vec3 delta) {
        return HandoffConfig.ENABLED && RayMotion.isLong(delta) && !(entity instanceof Player) && entity.level() instanceof ServerLevel
            && (!entity.isTemporarilyActive || entity instanceof ItemEntity)
            && RayMotion.canLeave(entity)
            && RegionWalls.isWall(entity.level(), entity.position(), delta);
    }

    /**
     * 給 tick 分成移動前後兩段的實體使用。
     *
     * @param afterMove 移動完之後的部分，會在終點所在的區域執行
     * @return true 表示已經接手，呼叫端必須立刻結束
     */
    public static boolean start(final Entity entity, final Vec3 delta, final Runnable afterMove) {
        if (!leaves(entity, delta)) {
            return false;
        }
        final Vec3 wanted = entity.applyStuckSpeed(delta);
        final double moveY = entity.collideForHandoff(new Vec3(0.0, wanted.y, 0.0)).y;
        final BoxMotion motion = new BoxMotion(entity, delta, wanted, moveY, afterMove);
        entity.resetFallBeforeHandoff(new Vec3(wanted.x, moveY, wanted.z));
        if (!motion.finishLocally((ServerLevel)entity.level(), entity)) {
            entity.pendingMotion = motion;
        }
        return true;
    }

    /** 給其他實體使用：水平位移留到 tick 結束後才走。垂直位移已經由呼叫端走完。 */
    public static void startAfterTick(final Entity entity, final Vec3 horizontal) {
        final Vec3 wanted = entity.applyStuckSpeed(horizontal);
        entity.pendingMotion = new BoxMotion(entity, horizontal, wanted, 0.0, null);
    }

    boolean passesWalls() {
        return this.passesWalls;
    }

    /** 這個 tick 原本要移動多遠。 */
    Vec3 requested() {
        return this.delta;
    }

    private boolean alongX() {
        return (this.phase == 0) == this.xFirst;
    }

    private double wantedAlong() {
        return this.alongX() ? this.wanted.x : this.wanted.z;
    }

    // 準備目前這個軸要檢查的範圍
    private void begin() {
        this.started = true;
        final boolean alongX = this.alongX();
        double move = this.wantedAlong();
        if (this.border != null && !this.passesWalls) {
            move = alongX ? CollisionUtil.collideX(this.border, this.box, move) : CollisionUtil.collideZ(this.border, this.box, move);
        }
        this.reach = move;
        final double min = alongX ? this.box.minX : this.box.minZ;
        final double max = alongX ? this.box.maxX : this.box.maxZ;
        // 外側多一格：比一格大的碰撞箱（例如柵欄）會伸到相鄰的區塊
        final int low = Mth.floor(min + Math.min(move, 0.0) - 1.0) >> 4;
        final int high = Mth.floor(max + Math.max(move, 0.0) + 1.0) >> 4;
        this.next = move < 0.0 ? high : low;
        this.last = move < 0.0 ? low : high;
    }

    private void endPhase(final double moved) {
        if (this.alongX()) {
            this.moveX = moved;
            this.box = this.box.move(moved, 0.0, 0.0);
        } else {
            this.moveZ = moved;
            this.box = this.box.move(0.0, 0.0, moved);
        }
        ++this.phase;
        this.started = false;
    }

    /** 目前這一段裡有載入的區塊；都沒載入時回傳 false。 */
    private boolean findLoaded(final ServerLevel world, final int[] into) {
        final boolean alongX = this.alongX();
        final int low = Mth.floor((alongX ? this.box.minZ : this.box.minX) - 1.0) >> 4;
        final int high = Mth.floor((alongX ? this.box.maxZ : this.box.maxX) + 1.0) >> 4;
        for (int side = low; side <= high; ++side) {
            final int chunkX = alongX ? this.next : side;
            final int chunkZ = alongX ? side : this.next;
            if (loaded(world, chunkX, chunkZ) != null) {
                into[0] = chunkX;
                into[1] = chunkZ;
                return true;
            }
        }
        return false;
    }

    @Override
    boolean advance(final ServerLevel world) {
        final int[] chunk = new int[2];
        while (this.phase < 2) {
            if (!this.started) {
                this.begin();
            }
            final double move = this.reach;
            if (move == 0.0 || this.passesWalls) {
                this.endPhase(move);
                continue;
            }
            final int step = move < 0.0 ? -1 : 1;
            boolean collided = false;
            for (; step > 0 ? this.next <= this.last : this.next >= this.last; this.next += step) {
                if (!this.findLoaded(world, chunk)) {
                    continue;
                }
                if (!owns(world, chunk[0], chunk[1])) {
                    return false;
                }
                final double moved = this.collideInChunk(world, move);
                if (moved != move) {
                    this.endPhase(moved);
                    collided = true;
                    break;
                }
            }
            if (!collided) {
                this.endPhase(move);
            }
        }
        return true;
    }

    private double collideInChunk(final ServerLevel world, final double move) {
        final boolean alongX = this.alongX();
        final AABB swept = alongX ? this.box.expandTowards(move, 0.0, 0.0) : this.box.expandTowards(0.0, 0.0, move);
        final double low = this.next << 4;
        final AABB part = alongX
            ? new AABB(Math.max(swept.minX, low - 1.0), swept.minY, swept.minZ, Math.min(swept.maxX, low + 17.0), swept.maxY, swept.maxZ)
            : new AABB(swept.minX, swept.minY, Math.max(swept.minZ, low - 1.0), swept.maxX, swept.maxY, Math.min(swept.maxZ, low + 17.0));
        final List<VoxelShape> voxels = new ArrayList<>();
        final List<AABB> boxes = new ArrayList<>();
        CollisionUtil.getEntityHardCollisions(world, this.entity, part, boxes, 0, null);
        // 區域邊緣的區塊如果是這個 tick 才載入，外側的緩衝要等 tick 結束才會併進來，一般的檢查會把那裡當成牆
        CollisionUtil.getCollisionsForBlocksOrWorldBorder(world, this.entity, part, voxels, boxes, CollisionUtil.COLLISION_FLAG_OWNED_CHUNKS, null);
        if (alongX) {
            return CollisionUtil.performVoxelCollisionsX(this.box, CollisionUtil.performAABBCollisionsX(this.box, move, boxes), voxels);
        }
        return CollisionUtil.performVoxelCollisionsZ(this.box, CollisionUtil.performAABBCollisionsZ(this.box, move, boxes), voxels);
    }

    @Override
    int chunkX() {
        final int[] chunk = new int[2];
        return this.findLoaded((ServerLevel)this.entity.level(), chunk) ? chunk[0] : CoordinateUtils.getChunkX(this.from);
    }

    @Override
    int chunkZ() {
        final int[] chunk = new int[2];
        return this.findLoaded((ServerLevel)this.entity.level(), chunk) ? chunk[1] : CoordinateUtils.getChunkZ(this.from);
    }

    @Override
    int upcoming(final long[] into) {
        return 0;
    }

    @Override
    Vec3 destination() {
        return this.from.add(new Vec3(this.moveX, this.moveY, this.moveZ));
    }

    @Override
    boolean beforeDeparture(final Entity entity) {
        if (this.afterMove == null) {
            // 呼叫 move 之後，這個 tick 剩下的部分可能又移動過
            this.startFromEntity();
            if (this.finishLocally((ServerLevel)entity.level(), entity)) {
                return false;
            }
        }
        entity.applyEffectsBeforeHandoff(this.from, this.from.add(this.wanted));
        return !entity.isRemoved() && !(entity.portalProcess != null && entity.portalProcess.isInsidePortalThisTick());
    }

    @Override
    void finish(final Entity entity) {
        final Vec3 moved = new Vec3(this.moveX, this.moveY, this.moveZ);
        if (this.afterMove == null) {
            entity.finishHandoffMove(this.from, this.wanted, moved);
            return;
        }
        entity.arrivingFrom = this.from;
        entity.arrivingMovement = moved;
        entity.move(MoverType.SELF, this.delta);
        if (!entity.isRemoved()) {
            this.afterMove.run();
        }
    }
}
