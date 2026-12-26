package lightcone.plugin;

import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaRegionScheduler;
import java.util.List;
import lightcone.config.LightConeConfig;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitWorker;

/**
 * 核心自己要用的零件，保留伺服器建立時的那一份。
 *
 * <p>有些外掛會直接改寫 {@link CraftServer} 的欄位，把排程器換成自己的。換上去的物件常常不是欄位宣告的類別，
 * 核心再拿來用的話，全域執行緒與關閉伺服器的流程都會中斷。外掛從 API 拿到的仍是它換上去的那一份。
 *
 * <p>外掛管理員不在這裡：它的類別是 final，換上去的一定不是同一種，JVM 會直接當掉，核心沒有機會處理。
 */
public final class CoreParts {

    private static final boolean KEEPS = LightConeConfig.get().crashProtection.keepCoreParts();

    private static CraftScheduler scheduler;
    private static FoliaGlobalRegionScheduler globalScheduler;
    private static FoliaRegionScheduler regionScheduler;

    private CoreParts() {}

    /** 建立伺服器時呼叫，這時還沒有任何外掛。 */
    public static void remember(final CraftScheduler scheduler, final FoliaGlobalRegionScheduler globalScheduler,
                                final FoliaRegionScheduler regionScheduler) {
        CoreParts.scheduler = scheduler;
        CoreParts.globalScheduler = globalScheduler;
        CoreParts.regionScheduler = regionScheduler;
    }

    public static CraftScheduler scheduler() {
        return KEEPS && scheduler != null ? scheduler : (CraftScheduler)Bukkit.getScheduler();
    }

    public static FoliaGlobalRegionScheduler globalScheduler() {
        return KEEPS && globalScheduler != null ? globalScheduler : (FoliaGlobalRegionScheduler)Bukkit.getGlobalRegionScheduler();
    }

    public static FoliaRegionScheduler regionScheduler() {
        return KEEPS && regionScheduler != null ? regionScheduler : (FoliaRegionScheduler)Bukkit.getRegionScheduler();
    }

    /** 核心與外掛換上去的排程器都要取消，否則外掛停用之後工作還在執行。 */
    public static void cancelTasks(final Plugin plugin) {
        final CraftScheduler own = scheduler();
        own.cancelTasks(plugin);
        final Object current = Bukkit.getScheduler();
        if (current != own) {
            Bukkit.getScheduler().cancelTasks(plugin);
        }
    }

    public static List<BukkitWorker> activeWorkers() {
        return scheduler().getActiveWorkers();
    }
}
