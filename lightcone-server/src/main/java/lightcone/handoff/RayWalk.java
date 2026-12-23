package lightcone.handoff;

import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * 沿著射線逐格找方塊，走完一個區塊就停下來，下一個區塊可以換另一條執行緒接著走。
 *
 * <p>每一格的走法必須和 {@code Level#fastClip} 相同，結果才會和一次走完一樣。只支援不檢查流體的射線。
 */
final class RayWalk {

    final Vec3 from;
    final Vec3 to;

    private final int stepX;
    private final int stepY;
    private final int stepZ;
    private final double deltaX;
    private final double deltaY;
    private final double deltaZ;

    private int x;
    private int y;
    private int z;
    private double nextX;
    private double nextY;
    private double nextZ;

    /** 目前走到射線的哪裡，0 是起點，1 是終點。 */
    private double progress;
    private boolean finished;

    RayWalk(final Vec3 from, final Vec3 to) {
        this.from = from;
        this.to = to;

        final double adjX = CollisionUtil.COLLISION_EPSILON * (from.x - to.x);
        final double adjY = CollisionUtil.COLLISION_EPSILON * (from.y - to.y);
        final double adjZ = CollisionUtil.COLLISION_EPSILON * (from.z - to.z);
        final double fromX = from.x + adjX;
        final double fromY = from.y + adjY;
        final double fromZ = from.z + adjZ;
        final double diffX = (to.x - adjX) - fromX;
        final double diffY = (to.y - adjY) - fromY;
        final double diffZ = (to.z - adjZ) - fromZ;

        this.finished = adjX == 0.0 && adjY == 0.0 && adjZ == 0.0;
        this.x = Mth.floor(fromX);
        this.y = Mth.floor(fromY);
        this.z = Mth.floor(fromZ);
        this.stepX = (int)Math.signum(diffX);
        this.stepY = (int)Math.signum(diffY);
        this.stepZ = (int)Math.signum(diffZ);
        this.deltaX = diffX == 0.0 ? Double.MAX_VALUE : Math.signum(diffX) / diffX;
        this.deltaY = diffY == 0.0 ? Double.MAX_VALUE : Math.signum(diffY) / diffY;
        this.deltaZ = diffZ == 0.0 ? Double.MAX_VALUE : Math.signum(diffZ) / diffZ;
        this.nextX = this.deltaX * (diffX > 0.0 ? (1.0 - Mth.frac(fromX)) : Mth.frac(fromX));
        this.nextY = this.deltaY * (diffY > 0.0 ? (1.0 - Mth.frac(fromY)) : Mth.frac(fromY));
        this.nextZ = this.deltaZ * (diffZ > 0.0 ? (1.0 - Mth.frac(fromZ)) : Mth.frac(fromZ));
    }

    private RayWalk(final RayWalk other) {
        this.from = other.from;
        this.to = other.to;
        this.stepX = other.stepX;
        this.stepY = other.stepY;
        this.stepZ = other.stepZ;
        this.deltaX = other.deltaX;
        this.deltaY = other.deltaY;
        this.deltaZ = other.deltaZ;
        this.x = other.x;
        this.y = other.y;
        this.z = other.z;
        this.nextX = other.nextX;
        this.nextY = other.nextY;
        this.nextZ = other.nextZ;
        this.progress = other.progress;
        this.finished = other.finished;
    }

    RayWalk copy() {
        return new RayWalk(this);
    }

    int chunkX() {
        return this.x >> 4;
    }

    int chunkZ() {
        return this.z >> 4;
    }

    boolean finished() {
        return this.finished;
    }

    /** 目前走到的位置。 */
    Vec3 position() {
        return this.finished ? this.to : this.from.lerp(this.to, this.progress);
    }

    /** 走到下一個區塊或終點為止，不看方塊。 */
    void skipChunk() {
        final int chunkX = this.chunkX();
        final int chunkZ = this.chunkZ();
        while (this.advance() && this.chunkX() == chunkX && this.chunkZ() == chunkZ);
    }

    /** 走完目前的區塊。碰到方塊就回傳；回傳 null 時用 {@link #finished()} 分辨是到了終點還是下一個區塊。 */
    @Nullable BlockHitResult walkChunk(final Level level, final LevelChunk chunk, final ClipContext context) {
        final int chunkX = this.chunkX();
        final int chunkZ = this.chunkZ();
        final LevelChunkSection[] sections = chunk.getSections();
        final int minSection = WorldUtil.getMinSection(level);
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int lastSectionY = Integer.MIN_VALUE;
        PalettedContainer<BlockState> states = null;

        do {
            final int sectionY = this.y >> 4;
            if (sectionY != lastSectionY) {
                lastSectionY = sectionY;
                final int index = sectionY - minSection;
                states = index >= 0 && index < sections.length ? sections[index].getStates() : null;
            }
            final BlockState state;
            if (states != null && !(state = states.get((this.x & 15) | ((this.z & 15) << 4) | ((this.y & 15) << 8))).isAir()) {
                pos.set(this.x, this.y, this.z);
                final VoxelShape shape = context.getBlockShape(state, level, pos);
                final BlockHitResult hit = shape.isEmpty() ? null : level.clipWithInteractionOverride(this.from, this.to, pos, shape, state);
                if (hit != null) {
                    return hit;
                }
            }
        } while (this.advance() && this.chunkX() == chunkX && this.chunkZ() == chunkZ);

        return null;
    }

    // 前進一格，已經在終點時回傳 false
    private boolean advance() {
        if (this.nextX > 1.0 && this.nextY > 1.0 && this.nextZ > 1.0) {
            this.finished = true;
            this.progress = 1.0;
            return false;
        }
        if (this.nextX < this.nextY) {
            if (this.nextX < this.nextZ) {
                this.x += this.stepX;
                this.progress = this.nextX;
                this.nextX += this.deltaX;
            } else {
                this.z += this.stepZ;
                this.progress = this.nextZ;
                this.nextZ += this.deltaZ;
            }
        } else if (this.nextY < this.nextZ) {
            this.y += this.stepY;
            this.progress = this.nextY;
            this.nextY += this.deltaY;
        } else {
            this.z += this.stepZ;
            this.progress = this.nextZ;
            this.nextZ += this.deltaZ;
        }
        return true;
    }

    BlockHitResult miss() {
        return BlockHitResult.miss(
            this.to,
            Direction.getApproximateNearest(this.from.x - this.to.x, this.from.y - this.to.y, this.from.z - this.to.z),
            BlockPos.containing(this.to.x, this.to.y, this.to.z)
        );
    }
}
