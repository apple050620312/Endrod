package lightcone.handoff;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

/**
 * 一個 tick 裡還沒走完的移動。每次只在擁有 {@link #chunkX()}、{@link #chunkZ()} 的區域裡前進，換區域時接著走。
 */
public abstract class Motion {

    /** 沿著目前區域擁有且已載入的區塊前進，回傳 true 表示已經知道終點。 */
    abstract boolean advance(ServerLevel world);

    /** 下一個要處理的區塊。 */
    abstract int chunkX();

    abstract int chunkZ();

    /** 把接下來會經過、需要載入的區塊寫進陣列，回傳個數。 */
    abstract int upcoming(long[] into);

    /** 終點，走完之後才有意義。 */
    abstract Vec3 destination();

    /** 離開來源區域之前要做的事。回傳 false 表示不離開。 */
    abstract boolean beforeDeparture(Entity entity);

    /** 在終點所在的區域接著做完這個 tick。 */
    abstract void finish(Entity entity);

    /** 不必離開目前的區域就能走完時，直接走完。實體這時還在原本的位置。 */
    final boolean finishLocally(final ServerLevel world, final Entity entity) {
        if (!this.advance(world)) {
            return false;
        }
        final Vec3 to = this.destination();
        final int chunkX = CoordinateUtils.getChunkX(to);
        final int chunkZ = CoordinateUtils.getChunkZ(to);
        if (!owns(world, chunkX, chunkZ) || loaded(world, chunkX, chunkZ) == null) {
            return false;
        }
        this.finish(entity);
        return true;
    }

    static boolean owns(final ServerLevel world, final int chunkX, final int chunkZ) {
        return world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ) == TickRegionScheduler.getCurrentRegion();
    }

    static LevelChunk loaded(final ServerLevel world, final int chunkX, final int chunkZ) {
        return world.getChunkSource().getChunkAtIfLoadedImmediately(chunkX, chunkZ);
    }
}
