package lightcone.command;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import lightcone.plugin.CrossRegionConflictException;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.RegionAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * 原版指令的工作排程。對象在目前區域或獨占期間立刻執行，
 * 結果與錯誤透過 {@link CommandRun} 回到指令本身，{@code execute store}、函式與後面的指令才會看到正確的數值。
 */
public final class CommandTasks {

    private CommandTasks() {}

    /** @return 可以立刻存取這個實體，照單一主執行緒的寫法執行 */
    public static boolean sync(final Entity entity) {
        if (!ExclusiveCommands.isHeld()) {
            return ExclusiveCommands.isEnabled() && TickThread.isTickThreadFor(entity);
        }
        RegionAccess.beforeEntity(WorldEdits.arrive(entity));
        return true;
    }

    /** 給排程入口使用：對方做到一半、現在不能存取時回傳 false，改成一般的排程。 */
    public static boolean trySync(final Entity entity) {
        try {
            return sync(entity);
        } catch (final CrossRegionConflictException ex) {
            return false;
        }
    }

    /** @return 可以立刻存取這個區塊；獨占期間會換到它所在的區域 */
    public static boolean sync(final ServerLevel level, final int chunkX, final int chunkZ) {
        if (!ExclusiveCommands.isHeld()) {
            return ExclusiveCommands.isEnabled() && TickThread.isTickThreadFor(level, chunkX, chunkZ);
        }
        RegionAccess.claim(level, chunkX, chunkZ);
        return true;
    }

    public static boolean syncAll(final Collection<? extends Entity> entities) {
        if (ExclusiveCommands.isHeld()) {
            return true;
        }
        for (final Entity entity : entities) {
            if (!sync(entity)) {
                return false;
            }
        }
        return ExclusiveCommands.isEnabled();
    }

    @SuppressWarnings("unchecked")
    public static <T extends Entity> void entity(final T entity, final Consumer<T> run, final Consumer<T> retired) {
        if (sync(entity)) {
            run.accept(entity);
        } else {
            entity.getBukkitEntity().taskScheduler.schedule(run, retired, 1L);
        }
    }

    public static void global(final Runnable run) {
        if (ExclusiveCommands.isHeld() || ExclusiveCommands.isEnabled() && RegionizedServer.isGlobalTickThread()) {
            run.run();
        } else {
            RegionizedServer.getInstance().addTask(run);
        }
    }

    public static void region(final ServerLevel level, final int chunkX, final int chunkZ, final Runnable run) {
        if (sync(level, chunkX, chunkZ)) {
            run.run();
        } else {
            RegionizedServer.getInstance().taskQueue.queueOrExecuteTickTask(level, chunkX, chunkZ, run);
        }
    }

    /** 先載入範圍內的區塊再執行；對象都在目前區域或獨占期間不需要，存取時才同步載入。 */
    public static void loadChunks(
        final ServerLevel level, final BlockPos pos, final int radius, final ChunkStatus status, final Priority priority,
        final Consumer<List<ChunkAccess>> run
    ) {
        if (canLoad(level, pos.getX() - radius >> 4, pos.getX() + radius >> 4, pos.getZ() - radius >> 4, pos.getZ() + radius >> 4)) {
            run.accept(List.of());
        } else {
            level.moonrise$loadChunksAsync(pos, radius, status, priority, run);
        }
    }

    private static boolean canLoad(final ServerLevel level, final int minX, final int maxX, final int minZ, final int maxZ) {
        return ExclusiveCommands.isHeld() || ExclusiveCommands.isEnabled() && TickThread.isTickThreadFor(level, minX, minZ, maxX, maxZ);
    }

    public static void loadChunks(
        final ServerLevel level, final int minX, final int maxX, final int minZ, final int maxZ, final ChunkStatus status, final Priority priority,
        final Consumer<List<ChunkAccess>> run
    ) {
        if (canLoad(level, minX, maxX, minZ, maxZ)) {
            run.accept(List.of());
        } else {
            level.moonrise$loadChunksAsync(minX, maxX, minZ, maxZ, status, priority, run);
        }
    }
}
