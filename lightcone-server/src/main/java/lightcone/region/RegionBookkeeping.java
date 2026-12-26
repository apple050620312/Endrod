package lightcone.region;

import com.destroystokyo.paper.util.SneakyThrow;
import com.mojang.logging.LogUtils;
import java.util.concurrent.TimeUnit;
import lightcone.config.LightConeConfig;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 區域合併與分割到一半時碰到錯誤，仍要把流程做完。
 *
 * <p>分割時 section 已經換到新的區域，新的區域要等資料分完才登記。分資料時丟出例外的話，這些區域永遠沒有登記，
 * 也不會執行；之後附近的區塊載入、要併入它們時，登記表裡找不到，整台伺服器會停止。
 */
public final class RegionBookkeeping {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final RateLimitedLog LIMIT = new RateLimitedLog(1L, TimeUnit.MINUTES);

    private RegionBookkeeping() {}

    /** 關閉時照 Folia 的做法，由呼叫者讓伺服器停止。 */
    private static boolean isEnabled() {
        return LightConeConfig.get().crashProtection.finishRegionChanges();
    }

    /** 搬移其中一筆或一種資料時丟出例外。記錄之後繼續搬其他的；關閉時照樣丟出。同一種資料一分鐘最多記錄一次。 */
    public static void failed(final String step, final @Nullable Object data, final Throwable thrown) {
        if (!isEnabled()) {
            SneakyThrow.sneaky(thrown);
        }
        final String kind = data == null ? "?" : data.getClass().getName();
        final long skipped = LIMIT.acquire(step + "/" + kind);
        if (skipped >= 0L) {
            LOGGER.error("區域{}時，有資料沒有搬完（{}）。其他資料照常處理，區域繼續執行（這段時間另外略過 {} 次）", step, kind, skipped, thrown);
        }
    }

    /**
     * 結束一個區域時，登記表裡不是它。
     *
     * @return 已經記錄，可以繼續合併；關閉時是 {@code false}
     */
    public static boolean continuesWithout(final Object region, final @Nullable Object registered) {
        if (!isEnabled()) {
            return false;
        }
        LOGGER.error("結束區域 {} 時，登記的是 {}。它的區塊與資料照常交給接手的區域", region, registered == null ? "空的" : registered, new Throwable("呼叫位置"));
        return true;
    }
}
