package lightcone.world;

import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import lightcone.plugin.PluginContext;
import org.slf4j.Logger;

/**
 * 區域停下來等待時，所在的世界被卸載了。
 *
 * <p>這個世界已經存檔並關閉檔案，剩下的 tick 不可以做完：實體可能帶著已存檔的內容前往別的世界而變成兩份。由區域 tick 的
 * 最外層接住並視為正常結束。途中會攔下所有例外的地方要先呼叫 {@link #rethrow}。
 */
public final class WorldUnloadedException extends RuntimeException {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final WorldUnloadedException INSTANCE = new WorldUnloadedException();

    private WorldUnloadedException() {
        super("World was unloaded while its region was paused", null, false, false);
    }

    /** 這條執行緒正在執行的區域，所屬的世界是否已經卸載。 */
    public static boolean isHomeClosed() {
        return TickRegionScheduler.getCurrentTickingTask() instanceof final TickRegionScheduler.RegionScheduleHandle handle
            && handle.region != null && handle.region.world.lightcone$state.isClosed();
    }

    /** 等待之後呼叫。外掛程式碼內不會丟出：外掛可以卸載自己所在的世界，之後的程式碼要能照常執行。 */
    public static void check() {
        if (isHomeClosed() && !PluginContext.inPluginCode()) {
            throw INSTANCE;
        }
    }

    /** 攔下所有例外的地方先呼叫。世界已經卸載時，不可以再移除實體或把玩家斷線，要讓這個 tick 直接結束。 */
    public static void rethrow(final Throwable thrown) {
        if (!PluginContext.inPluginCode() && ends(thrown)) {
            throw INSTANCE;
        }
    }

    /** @return 世界已經卸載，這個例外不代表區域故障 */
    public static boolean ends(final Throwable thrown) {
        if (thrown == INSTANCE) {
            return true;
        }
        if (thrown instanceof VirtualMachineError || !isHomeClosed()) {
            return false;
        }
        Throwable cause = thrown;
        for (int i = 0; cause != null && cause != INSTANCE && i < 16; ++i) {
            cause = cause.getCause();
        }
        if (cause != INSTANCE) {
            LOGGER.warn("世界卸載之後，它的區域還沒做完的步驟失敗", thrown);
        }
        return true;
    }
}
