package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.concurrent.TimeUnit;
import lightcone.config.LightConeConfig;
import lightcone.plugin.DirectMoves;
import lightcone.plugin.PluginTiers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 不屬於目前執行緒的實體，不可以被改位置。
 *
 * <p>Folia 先寫入座標才檢查擁有權，所以例外丟出時座標已經錯了；傳送途中的實體不在任何世界裡，連檢查都沒有，
 * 抵達時座標不在目的地的區域，整台伺服器會停止。這裡在寫入之前就檢查：Folia 會丟例外的照樣丟，不會丟的略過。
 */
public final class ForeignMoves {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(1L, TimeUnit.MINUTES);
    private static final int MAX_ROUNDS = 16;
    /** 途中的實體不屬於任何執行緒，和 {@link Entity#lightcone$mover} 比較用。 */
    private static final Object NOBODY = new Object();

    public static final boolean REJECTS = LightConeConfig.get().crashProtection.rejectForeignMoves();

    /** 實體不在世界裡，由 {@link #check} 接著判斷。 */
    public static final int ABSENT = 0;
    public static final int ALLOW = 1;
    public static final int SKIP = 2;
    /** 實體剛好抵達或離開，先前判斷過的都不算數。 */
    public static final int AGAIN = 3;
    /** 原本屬於別的區域，檢查途中取得了。取得之前的判斷不算數，取得之後不會再變。 */
    public static final int ACQUIRED = 4;

    private ForeignMoves() {}

    /** 正要離開世界，或即將放進目的地：完成之前只有目前的執行緒可以改位置。 */
    public static void hold(final Entity entity) {
        if (REJECTS) {
            entity.lightcone$mover = Thread.currentThread();
        }
    }

    /** 已經離開世界，等待目的地載入。 */
    public static void depart(final Entity entity) {
        if (REJECTS) {
            entity.lightcone$mover = NOBODY;
        }
    }

    /** 剛登記到世界裡。從這裡開始由所在的區域管理，又離開的話會重新標記。 */
    public static void entered(final Entity entity) {
        if (entity.lightcone$mover != null) {
            entity.lightcone$mover = null;
        }
    }

    /**
     * 抵達的流程做完了。加入世界的在 {@link #entered} 清掉標記，這裡清掉途中被移除的。放進世界時觸發的事件又把它傳走，
     * 或改由別的區域加入世界的話，維持標記，等它真的加入。
     */
    public static void settle(final Entity entity) {
        if (entity.lightcone$mover == Thread.currentThread() && entity.isRemoved()) {
            entity.lightcone$mover = null;
        }
    }

    /** 等待期間已經算好目的地，由核心更新途中的位置。不在途中時不改變任何狀態。 */
    public static void takeOver(final Entity entity) {
        if (entity.lightcone$mover != null) {
            entity.lightcone$mover = Thread.currentThread();
        }
    }

    /**
     * 寫入座標之前呼叫。外掛要把實體移到別的區域時先取得兩邊，其他情況確認實體屬於目前的執行緒。
     *
     * @return 可以寫入；{@code false} 時已經用別的方式處理完，或不可以改而且已經記錄
     * @throws NotOwnedException 實體在世界裡，但屬於別的區域
     */
    public static boolean prepare(final Entity entity, final double x, final double y, final double z) {
        boolean held = false;
        for (int round = 0; round < MAX_ROUNDS; ++round) {
            final EntityInLevelCallback callback = entity.getLevelCallback();
            if (DirectMoves.mayCross(entity, x, z)) {
                final DirectMoves.Next next = DirectMoves.before(entity, x, y, z);
                if (next != DirectMoves.Next.CHECK) {
                    return next == DirectMoves.Next.WRITE;
                }
            }
            if (!REJECTS) {
                return true;
            }
            switch (check(entity, callback)) {
                case ALLOW -> {
                    return true;
                }
                case SKIP -> {
                    return false;
                }
                case ACQUIRED -> {
                    if (held) {
                        return true; // 上一輪就取得了，這一輪只是把目前區域換回來，再判斷一次結果也相同
                    }
                    held = true;
                }
                default -> held = false;
            }
        }
        report(entity); // 每次檢查時都剛好換了地方
        return false;
    }

    /**
     * 實體屬不屬於目前的執行緒。
     *
     * @param callback 這次讀到的 {@link Entity#getLevelCallback()}
     * @return {@link #ALLOW}、{@link #SKIP}（已經記錄）、{@link #AGAIN} 或 {@link #ACQUIRED}
     * @throws NotOwnedException 實體在世界裡，但屬於別的區域
     */
    public static int check(final Entity entity, final EntityInLevelCallback callback) {
        final int result = callback.lightcone$beforeMove();
        return result == ABSENT ? whileAbsent(entity, callback) : result;
    }

    /** 不在世界裡：還沒加入、已經移除，或正在前往別的地方。 */
    private static int whileAbsent(final Entity entity, final EntityInLevelCallback callback) {
        final Object mover = entity.lightcone$mover;
        if (mover != null ? mover == Thread.currentThread()
            : entity.handoff == null || TickThread.isTickThread() && TickThread.isTickThreadFor(entity)) {
            // 離開時會先標記才移出世界，所以標記是空的而登記沒有變，就不是在途中
            return entity.getLevelCallback() == callback ? ALLOW : AGAIN;
        }
        report(entity);
        return SKIP;
    }

    /** 在世界裡，原本不屬於目前的執行緒，但核心允許這次存取。 */
    public static int acquired(final Entity entity, final EntityInLevelCallback callback) {
        if (entity.getLevelCallback() != callback) {
            return AGAIN;
        }
        return TickThread.isTickThreadFor(entity) ? ACQUIRED : ALLOW;
    }

    /** 記錄是哪個外掛。每個外掛一分鐘最多一行。 */
    public static void report(final Entity entity) {
        final PluginMeta plugin = PluginTiers.caller();
        final String name = plugin == null ? "" : plugin.getName();
        final long skipped = LIMIT.acquire(name);
        if (skipped >= 0L) {
            LOGGER.warn("{}要改變 {} 的位置，但它正在傳送，或已經在別的區域、別的世界。位置維持不變（這段時間另外略過 {} 次）",
                plugin == null ? "伺服器" : "外掛 " + name + " ", kind(entity), skipped);
        }
    }

    /**
     * 實體更新所在區塊的途中又被移動，上游每次都印出呼叫堆疊。同一種實體一分鐘最多印一次。
     *
     * @return 這次不用印
     */
    public static boolean omitsReport(final Entity entity) {
        if (!REJECTS) {
            return false;
        }
        final long skipped = LIMIT.acquire("section/" + kind(entity));
        if (skipped > 0L) {
            LOGGER.error("{} 更新所在區塊的途中又被移動，這段時間另外略過 {} 次相同的訊息", kind(entity), skipped);
        }
        return skipped < 0L;
    }

    /** 抵達時發現途中被改過。 */
    public static void reportRestored(final Entity entity, final Vec3 expected, final Vec3 found, final @Nullable Entity vehicle) {
        final long skipped = LIMIT.acquire("arrival/" + kind(entity));
        if (skipped >= 0L) {
            LOGGER.warn("{} 在傳送途中被改過，已經恢復：位置應該是 {}，被改成 {}；坐上的載具：{}（這段時間另外恢復 {} 次）",
                kind(entity), expected, found, vehicle == null ? "沒有" : kind(vehicle), skipped);
        }
    }

    private static String kind(final Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
    }
}
