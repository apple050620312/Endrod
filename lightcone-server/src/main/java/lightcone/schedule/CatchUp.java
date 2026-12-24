package lightcone.schedule;

import io.papermc.paper.configuration.GlobalConfiguration;
import lightcone.config.LightConeConfig;

/** 區域落後時要補跑幾個 tick，對應 {@code paper-global.yml} 的 {@code misc.catchup-ticks}。 */
public final class CatchUp {

    private CatchUp() {}

    /**
     * 這次 tick 要算作經過幾個 tick 的時間。
     *
     * <p>沒有設定時一次消化全部落後的時間：所有區域共用執行緒，停頓後一起補跑會讓落後拖得更久。
     */
    public static long ticksToConsume(final long behind) {
        if (behind <= 1L) {
            return 1L;
        }
        return LightConeConfig.get().threads.honorCatchupTicks() ? ticksToConsume(behind, GlobalConfiguration.get().misc.catchupTicks.or(1)) : behind;
    }

    static long ticksToConsume(final long behind, final int catchUp) {
        return Math.max(1L, behind - Math.max(1, catchUp) + 1L);
    }
}
