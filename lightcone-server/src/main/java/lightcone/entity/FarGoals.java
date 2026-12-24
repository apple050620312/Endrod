package lightcone.entity;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lightcone.region.NotOwnedException;
import lightcone.region.RateLimitedLog;
import lightcone.world.WorldUnloadedException;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.slf4j.Logger;

/**
 * 生物記住的位置在別的區域。
 *
 * <p>外掛把生物傳到遠處時留著同一個物件，牠走到一半的路徑與正在做的事也都留著。單一主執行緒的伺服器這時會載入原本的區塊再讀取；
 * 這裡讀不到，如果每次都丟出例外，牠的 tick 永遠做不完，會一直停在原地。
 */
public final class FarGoals {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(10L, TimeUnit.SECONDS);

    private FarGoals() {}

    /** @return 這個方塊可以在目前的區域讀取。和實體在同一個區塊時一定可以，不必查區域 */
    public static boolean isReadable(final Entity entity, final BlockPos pos) {
        final int chunkX = pos.getX() >> 4;
        final int chunkZ = pos.getZ() >> 4;
        return chunkX == entity.moonrise$getSectionX() && chunkZ == entity.moonrise$getSectionZ() || TickThread.isTickThreadFor(entity.level(), chunkX, chunkZ);
    }

    /** 生物的 tick 碰到別的區域而沒有做完時呼叫。停下牠正在做的事，下一個 tick 重新決定，不可以在同一個地方一直失敗。 */
    public static void abandon(final Mob mob) {
        attempt(mob, () -> mob.getNavigation().stop());
        stop(mob, mob.targetSelector);
        stop(mob, mob.getGoalSelector());
        stopBrain(mob);
    }

    private static void stop(final Mob mob, final GoalSelector selector) {
        for (final WrappedGoal goal : List.copyOf(selector.getAvailableGoals())) { // 外掛的行為停止時可能增減清單
            if (goal.isRunning()) {
                attempt(mob, goal::stop);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void stopBrain(final Mob mob) {
        attempt(mob, () -> ((Brain<Mob>)mob.getBrain()).stopAll((ServerLevel)mob.level(), mob));
    }

    /** 這裡已經在處理例外，再丟出去會停止整個區域。 */
    private static void attempt(final Mob mob, final Runnable stop) {
        try {
            stop.run();
        } catch (final Throwable exception) {
            WorldUnloadedException.rethrow(exception);
            final long skipped = NotOwnedException.causedBy(exception) ? -1L : LIMIT.acquire("stop");
            if (skipped >= 0L) {
                LOGGER.warn("停止 {} {} 的行為時失敗（同類訊息先前略過 {} 次）", mob.getClass().getSimpleName(), mob.getUUID(), skipped, exception);
            }
        }
    }
}
