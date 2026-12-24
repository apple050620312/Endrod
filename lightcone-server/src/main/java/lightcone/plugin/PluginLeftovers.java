package lightcone.plugin;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/** 外掛透過 Canvas 的外掛 API 留在各區域的東西。停用時要清掉：沒有指令可以恢復被暫停的區域，留著的資料也會讓外掛的類別一直佔用記憶體。 */
public final class PluginLeftovers {

    private static final Set<String> USERS = ConcurrentHashMap.newKeySet();

    private PluginLeftovers() {}

    /** 記下目前的呼叫是哪個外掛發出的；不是外掛時是 {@code null}。要走訪堆疊，只能用在不常呼叫的地方。 */
    public static @Nullable String remember() {
        final PluginMeta caller = PluginTiers.caller();
        if (caller == null) {
            return null;
        }
        USERS.add(caller.getName());
        return caller.getName();
    }

    /** 外掛停用之後呼叫。同一個外掛可能再次啟用並繼續使用先前的物件，所以只清掉已經放進區域的。 */
    public static void clear(final Plugin plugin) {
        final String name = plugin.getName();
        if (!USERS.contains(name)) {
            return;
        }
        RegionizedServer.getGlobalTickData().lightcone$pace().forget(name);
        for (final ServerLevel world : MinecraftServer.getServer().getAllLevels()) {
            world.regioniser.computeForAllRegions(region -> region.getData().lightcone$forget(name));
        }
    }
}
