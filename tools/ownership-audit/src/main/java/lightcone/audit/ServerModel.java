package lightcone.audit;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityInLevelCallback;

/** 直接查切區的資料，刻意不呼叫 {@code isTickThreadFor}，它寫錯時才抓得到。 */
public final class ServerModel implements WorldModel {

    private static final VarHandle LOADED;
    private static final VarHandle CALLBACK;
    /** 實體離開區域之後的 callback。和還沒加入過世界的 {@code NULL} 不同。 */
    private static final Class<?> LEFT_REGION;

    static {
        try {
            final MethodHandles.Lookup lookup = MethodHandles.lookup();
            LOADED = MethodHandles.privateLookupIn(LevelChunk.class, lookup).findVarHandle(LevelChunk.class, "loaded", boolean.class);
            CALLBACK = MethodHandles.privateLookupIn(Entity.class, lookup).findVarHandle(Entity.class, "levelCallback", EntityInLevelCallback.class);
            LEFT_REGION = Class.forName(EntityLookup.class.getName() + "$NoOpCallback", false, EntityLookup.class.getClassLoader());
        } catch (final ReflectiveOperationException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static boolean isLoaded(final LevelChunk chunk) {
        return (boolean)LOADED.get(chunk);
    }

    @Override
    public boolean isLoose(final Object target) {
        return target instanceof ItemStack || target instanceof Entity entity && !entity.isRemoved() && isInTransit(entity);
    }

    /** 傳送途中：已經離開原本的區域，還沒加入目的地。這時沒有任何區域擁有它。 */
    private static boolean isInTransit(final Entity entity) {
        return CALLBACK.get(entity).getClass() == LEFT_REGION;
    }

    @Override
    public boolean isLive(final Object root) {
        return switch (root) {
            case Entity entity -> !entity.hasNullCallback() && !entity.isRemoved() && !isInTransit(entity) && entity.level() instanceof ServerLevel;
            case BlockEntity block -> !block.isRemoved() && block.getLevel() instanceof ServerLevel world && isRegistered(world, block);
            case LevelChunk chunk -> chunk.getLevel() instanceof ServerLevel && isLoaded(chunk);
            case ChunkEntitySlices slices -> slices.world instanceof ServerLevel world
                && world.moonrise$getEntityLookup().getChunk(slices.chunkX, slices.chunkZ) == slices;
            case RegionizedWorldData ignored -> true;
            default -> false;
        };
    }

    /** 放置途中的方塊實體已經有世界，但還沒登記到區塊。 */
    private static boolean isRegistered(final ServerLevel world, final BlockEntity block) {
        final BlockPos pos = block.getBlockPos();
        final LevelChunk chunk = world.getChunkSource().getChunkAtIfLoadedImmediately(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && isLoaded(chunk);
    }

    @Override
    public boolean belongsTo(final Object root, final ThreadState.Access access) {
        if (root instanceof Entity entity) {
            return access.data() instanceof RegionizedWorldData data && data.world == entity.level() && data.hasEntity(entity);
        }
        if (root instanceof RegionizedWorldData) {
            return access.data() == root;
        }
        return access.region() == this.regionOf(root);
    }

    @Override
    public Object regionOf(final Object root) {
        return switch (root) {
            case Entity entity -> regionAt(entity.level(), entity.chunkPosition().x(), entity.chunkPosition().z());
            case BlockEntity block -> regionAt(block.getLevel(), block.getBlockPos().getX() >> 4, block.getBlockPos().getZ() >> 4);
            case LevelChunk chunk -> regionAt(chunk.getLevel(), chunk.getPos().x(), chunk.getPos().z());
            case ChunkEntitySlices slices -> regionAt(slices.world, slices.chunkX, slices.chunkZ);
            default -> null;
        };
    }

    private static Object regionAt(final Level world, final int chunkX, final int chunkZ) {
        return world instanceof ServerLevel server ? server.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ) : null;
    }

    @Override
    public ThreadState.Access currentRegion() {
        final ThreadedRegionizer.ThreadedRegion<?, ?> region = TickRegionScheduler.getCurrentRegion();
        return region == null ? null : new ThreadState.Access(region, TickRegionScheduler.getCurrentRegionizedWorldData());
    }

    @Override
    public boolean ownsEverything(final Thread thread) {
        return TickThread.isShutdownThread();
    }

    @Override
    public String describe(final Object root) {
        final String name = root.getClass().getName();
        return switch (root) {
            case Entity entity -> name + " #" + entity.getId() + " 區塊 " + pos(entity.chunkPosition()) + this.region(root);
            case BlockEntity block -> name + " " + block.getBlockPos().toShortString() + this.region(root);
            case LevelChunk chunk -> name + " " + pos(chunk.getPos()) + this.region(root);
            case ChunkEntitySlices slices -> name + " " + slices.chunkX + "," + slices.chunkZ + this.region(root);
            default -> name;
        };
    }

    /** 區域自己的 {@code toString} 會列出每個 section，太長。 */
    private String region(final Object root) {
        return this.regionOf(root) instanceof ThreadedRegionizer.ThreadedRegion<?, ?> region ? " 區域 #" + region.id : " 沒有區域";
    }

    private static String pos(final ChunkPos pos) {
        return pos.x() + "," + pos.z();
    }

    /** 區塊開始使用時，把分段與高度圖記到區塊名下；它們原本沒有指回區塊的欄位。 */
    public static void chunkLoaded(final Object loaded) {
        final LevelChunk chunk = (LevelChunk)loaded;
        for (final Object section : chunk.getSections()) {
            Auditor.link(chunk, section);
        }
        chunk.getHeightmaps().forEach(entry -> Auditor.link(chunk, entry.getValue()));
    }
}
