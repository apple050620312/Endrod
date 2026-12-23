package lightcone.world;

import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegions;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.slf4j.Logger;

/**
 * 沒有玩家超過 {@code pause-when-empty-seconds} 秒後暫停世界。設為 0 或負數就不會暫停。
 *
 * <p>由全域執行緒決定是否暫停。暫停時各區域只處理已送達的工作、區塊卸載與連線，
 * 玩家才能登入；登入後從下一個全域 tick 恢復。
 */
public final class EmptyServerPause {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Set<String> BLOCKING_PLUGINS = ConcurrentHashMap.newKeySet();
    private static long emptyTicks; // 只由全域執行緒讀寫
    private static volatile int pause; // 每次暫停的編號，0 表示沒有暫停
    private static int lastPause;

    private EmptyServerPause() {}

    public static boolean isPaused() {
        return pause != 0;
    }

    /** 外掛可以要求沒有玩家時也不要暫停。 */
    public static void setAllowedBy(final String plugin, final boolean allowed) {
        if (allowed) {
            BLOCKING_PLUGINS.remove(plugin);
        } else {
            BLOCKING_PLUGINS.add(plugin);
        }
    }

    /** 只由全域 tick 呼叫。回傳這個 tick 是否暫停。 */
    public static boolean update(final MinecraftServer server, final long tickCount) {
        final int seconds = server.lightcone$pauseWhenEmptySeconds();
        if (seconds <= 0) {
            emptyTicks = 0L;
            pause = 0;
            return false;
        }
        BLOCKING_PLUGINS.removeIf(name -> {
            final Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
            return plugin == null || !plugin.isEnabled();
        });
        if (server.getPlayerList().getPlayerCount() == 0 && !server.tickRateManager().isSprinting() && BLOCKING_PLUGINS.isEmpty()) {
            emptyTicks += tickCount;
        } else {
            emptyTicks = 0L;
        }
        if (emptyTicks < seconds * 20L) {
            pause = 0;
            return false;
        }
        if (pause == 0) {
            LOGGER.info("Server empty for {} seconds, pausing", seconds);
            SharedDataSaver.save(server);
            pause = ++lastPause;
        }
        return true;
    }

    /** 暫停時取代區域的一般 tick。 */
    public static void tickRegion(final TickRegions.TickRegionData region) {
        final RegionizedWorldData data = region.world.getCurrentWorldData();
        data.updateTickData();
        region.getTaskQueueData().drainTasks();
        final int current = pause;
        if (data.lightcone$savedForPause != current) {
            data.lightcone$savedForPause = current;
            region.world.getChunkSource().save(false);
        }
        region.world.getChunkSource().tick(() -> true, false);
        data.tickConnections();
    }
}
