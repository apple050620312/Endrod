package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import lightcone.entity.FarGoals;
import lightcone.config.LightConeConfig;
import lightcone.plugin.CrossRegionConflictException;
import lightcone.plugin.PluginTiers;
import lightcone.world.WorldUnloadedException;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import org.slf4j.Logger;

/**
 * 存取了不屬於目前區域的位置或實體。
 *
 * <p>和其他例外分開，因為它只代表「這裡現在不能處理」，不代表實體或方塊實體壞掉。原版在同樣的情況下能正常執行，
 * 所以不可以因此刪除實體、清掉容器或把玩家斷線。
 */
public final class NotOwnedException extends IllegalStateException {

    private static final long serialVersionUID = 1L;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(10L, TimeUnit.SECONDS);
    private static final int MAX_CAUSE_DEPTH = 16;
    /** 玩家連續這麼多個 tick 都無法處理就交給原本的流程斷線，否則會一直停在原地。 */
    public static final int MAX_CONNECTION_FAILURES = 100;

    public NotOwnedException(final String message) {
        super(message);
    }

    /** 記錄並建立例外，由呼叫者丟出。 */
    public static NotOwnedException report(final String reason, final String message) {
        final NotOwnedException exception = new NotOwnedException(message);
        final long skipped = LIMIT.acquire(reason);
        if (skipped >= 0L) {
            LOGGER.error("{}（同類訊息先前略過 {} 次）", message, skipped, exception);
        }
        PluginTiers.suggestQueued();
        return exception;
    }

    public static boolean causedBy(final Throwable thrown) {
        Throwable current = thrown;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; ++depth, current = current.getCause()) {
            if (current instanceof NotOwnedException || current instanceof CrossRegionConflictException) {
                return true;
            }
        }
        return false;
    }

    /** 實體 tick 丟出例外後呼叫。@return 實體沒有壞，要保留並在下一個 tick 再試 */
    public static boolean keep(final Entity entity, final Throwable thrown) {
        // 已經不屬於這裡的實體，刪除它本身就是跨區寫入
        final boolean owned = TickThread.isTickThreadFor(entity);
        if (!causedBy(thrown) && owned) {
            return false;
        }
        if (owned) {
            entity.pendingMotion = null; // 這個 tick 還沒走完的移動，不可以留到下一個 tick
        }
        final long skipped = LIMIT.acquire("entity");
        if (skipped >= 0L) {
            LOGGER.warn("{} {} 在 {} 的 tick 碰到別的區域，這個 tick 沒有做完，實體保留（同類訊息先前略過 {} 次）",
                entity.getClass().getSimpleName(), entity.getUUID(), entity.position(), skipped, thrown);
        }
        if (owned && entity instanceof final Mob mob) {
            FarGoals.abandon(mob);
        }
        return true;
    }

    /** 方塊實體 tick 丟出例外後呼叫。@return 方塊實體沒有壞，要保留 */
    public static boolean keep(final ServerLevel world, final BlockPos pos, final Throwable thrown) {
        if (!causedBy(thrown)) {
            return false;
        }
        final long skipped = LIMIT.acquire("block entity");
        if (skipped >= 0L) {
            LOGGER.warn("{} {} 的方塊實體 tick 碰到別的區域，這個 tick 沒有做完，方塊實體保留（同類訊息先前略過 {} 次）",
                world.dimension().identifier(), pos, skipped, thrown);
        }
        return true;
    }

    /** 世界 tick 的其中一步丟出例外後呼叫。@return 只是碰到別的區域，略過這一步，繼續處理其他的 */
    public static boolean skip(final String step, final ServerLevel world, final Object where, final Throwable thrown) {
        if (!causedBy(thrown)) {
            return false;
        }
        final long skipped = LIMIT.acquire(step);
        if (skipped >= 0L) {
            LOGGER.warn("{}在 {} {} 碰到別的區域，這一步沒有做完（同類訊息先前略過 {} 次）",
                step, world.dimension().identifier(), where, skipped, thrown);
        }
        return true;
    }

    /**
     * 核心排給區域或實體的工作丟出例外後呼叫。
     *
     * @return 只是碰到別的區域，放棄這件工作，區域繼續執行
     */
    public static boolean skipTask(final String step, final ServerLevel world, final Object where, final Throwable thrown) {
        WorldUnloadedException.rethrow(thrown);
        return LightConeConfig.get().regions.skipFailedTasks() && skip(step, world, where, thrown);
    }

    /**
     * 執行不可以只做一半的工作。碰到別的區域時先用 {@code recover} 收拾，例外照常丟出，由排程的地方記錄。
     *
     * @param recover 在同一條執行緒執行；它自己失敗時不影響原本的例外
     */
    public static void orElse(final Runnable work, final Runnable recover) {
        try {
            work.run();
        } catch (final Throwable thrown) {
            WorldUnloadedException.rethrow(thrown);
            if (LightConeConfig.get().regions.skipFailedTasks() && causedBy(thrown)) {
                try {
                    recover.run();
                } catch (final Throwable again) {
                    LOGGER.error("碰到別的區域之後，收拾時又失敗", again);
                }
            }
            throw thrown;
        }
    }

    /** 處理玩家連線丟出例外後呼叫。@return 這次不要斷線 */
    public static boolean keepConnection(final Throwable thrown, final int consecutiveFailures, final String name) {
        if (!causedBy(thrown) || consecutiveFailures > MAX_CONNECTION_FAILURES) {
            return false;
        }
        final long skipped = LIMIT.acquire("connection");
        if (skipped >= 0L) {
            LOGGER.warn("{} 的 tick 碰到別的區域，這個 tick 沒有做完，連線保留（同類訊息先前略過 {} 次）", name, skipped, thrown);
        }
        return true;
    }
}
