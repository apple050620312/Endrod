package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.plugin.AsyncReads;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 移動時的碰撞檢查：哪些區塊要當成牆。
 *
 * <p>只看區塊本身是不是屬於目前的區域：碰撞只讀取這個區塊，而執行中的區域不會失去任何 section。不可以看周圍：這個 tick
 * 才載入的區塊會在緩衝外側多出 section，它們要等 tick 結束才併進目前的區域，在那之前看起來像別的區域。
 */
public final class RegionWalls {

    /** 周圍多少區塊也要屬於自己。Folia 是 4。 */
    private static final int MARGIN_CHUNKS = CompactRegions.PRECISE_BORDERS ? 0 : 4;

    private RegionWalls() {}

    public static boolean isWall(final Level level, final int chunkX, final int chunkZ) {
        return !TickThread.isTickThreadFor(level, chunkX, chunkZ, MARGIN_CHUNKS) && !AsyncReads.isQueuedCaller(); // 外掛在自己的執行緒上問會不會碰撞時，沒有牆
    }

    /** 沿著 {@code delta} 移動時會不會碰到牆。碰撞箱會伸到相鄰的區塊，所以多看 1 個區塊。 */
    public static boolean isWall(final Level level, final Vec3 position, final Vec3 delta) {
        return !TickThread.isTickThreadFor(level, position, delta, MARGIN_CHUNKS + 1);
    }
}
