package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.concurrent.TimeUnit;
import lightcone.schedule.NextTick;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;

/**
 * 走到區域邊緣的方塊更新。
 *
 * <p>目標周圍都屬於目前區域時當場執行，沒有載入就同步載入，和原版相同。否則把這一筆排成目標位置的區域工作：工作參照會在
 * 目標周圍補上緩衝，和目前區域重疊就會合併，合併之後才輪到它執行。同一筆更新只會走其中一條路。
 */
public final class BoundaryUpdates {

    /** 執行一次方塊更新可能碰到的距離。 */
    public static final int UPDATE_REACH = 25;
    /** 絆線只讀寫沿線的方塊。 */
    public static final int TRIPWIRE_REACH = 4;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(60L, TimeUnit.SECONDS);
    /** 等待合併的上限。合併通常在兩個區域都結束目前的 tick 後就完成，超過代表有區域卡住。 */
    private static final int MAX_ATTEMPTS = 600;

    private BoundaryUpdates() {}

    public static boolean canRun(final Level level, final BlockPos pos, final int reach) {
        return TickThread.isTickThreadFor(level, pos, reach);
    }

    /** 區域保證涵蓋載入位置周圍的區塊數，最多 {@code wanted}。緩衝調小時，要求更大的範圍會永遠等不到。 */
    public static int reachableChunks(final ServerLevel level, final int wanted) {
        return Math.min(wanted, level.regioniser.emptySectionCreateRadius << level.regioniser.sectionChunkShift);
    }

    /** 可以當場更新時回傳方塊，必要時載入區塊；要改用 {@link #pass} 時回傳 null。 */
    public static BlockState stateFor(final BlockGetter level, final BlockPos pos) {
        if (!(level instanceof final ServerLevel world)) {
            return level.getBlockState(pos);
        }
        if (!canRun(world, pos, UPDATE_REACH)) {
            return null;
        }
        // 關閉伺服器時區塊系統不再載入
        return TickThread.isShutdownThread() || !world.lightcone$settings.borderUpdates ? world.getBlockStateIfLoaded(pos) : world.getBlockState(pos);
    }

    /** 方塊更新走到邊緣時使用。{@code redstone-across-regions} 關閉時直接丟棄。 */
    public static void pass(final Level level, final BlockPos pos, final int reach, final Runnable update) {
        if (level.lightcone$settings.borderUpdates) {
            defer(level, pos, reach, update);
        }
    }

    /** 等 {@code pos} 周圍都屬於同一個區域後，在那個區域執行 {@code update}。 */
    public static void defer(final Level level, final BlockPos pos, final int reach, final Runnable update) {
        defer(level, pos, reach, update, () -> {});
    }

    /** @param abandoned 一直等不到區域合併而放棄時，在擁有 {@code pos} 的執行緒執行 */
    static void defer(final Level level, final BlockPos pos, final int reach, final Runnable update, final Runnable abandoned) {
        if (level instanceof final ServerLevel world && !TickThread.isShutdownThread()) {
            queue(world, pos.immutable(), reach, update, abandoned, 1);
        }
    }

    /** 區域工作丟出例外會停掉伺服器，所以碰到更遠的區域時只放棄這一筆。其他例外代表真的壞掉，照樣丟出。 */
    static void run(final Runnable update, final Object where) {
        try {
            update.run();
        } catch (final RuntimeException ex) {
            if (!NotOwnedException.causedBy(ex)) {
                throw ex;
            }
            final long skipped = LIMIT.acquire("not owned");
            if (skipped >= 0L) {
                LOGGER.error("{} 延後的更新碰到別的區域，已放棄這一筆（同類訊息先前略過 {} 次）", where, skipped, ex);
            }
        }
    }

    private static void queue(final ServerLevel world, final BlockPos pos, final int reach, final Runnable update, final Runnable abandoned, final int attempt) {
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, pos.getX() >> 4, pos.getZ() >> 4, () -> {
            if (canRun(world, pos, reach)) {
                run(update, pos);
            } else if (attempt < MAX_ATTEMPTS) {
                NextTick.region(() -> queue(world, pos, reach, update, abandoned, attempt + 1));
            } else {
                final long skipped = LIMIT.acquire("dropped");
                if (skipped >= 0L) {
                    LOGGER.error("{} {} 的更新一直等不到區域合併，已放棄（同類訊息先前略過 {} 次）", world.dimension().identifier(), pos, skipped);
                }
                abandoned.run();
            }
        });
    }
}
