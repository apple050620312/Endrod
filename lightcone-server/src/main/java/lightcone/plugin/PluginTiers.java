package lightcone.plugin;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lightcone.config.LightConeConfig;
import net.minecraft.world.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.RegisteredListener;
import org.slf4j.Logger;

/** 決定外掛直接執行還是排隊執行。載入外掛時決定一次，之後不變。 */
public final class PluginTiers {

    /** 判斷個別處理函式能不能不排隊。沒有設定時全部排隊。 */
    public interface HandlerPolicy {

        /** 必須對同一個監聽者固定回傳相同結果；每次觸發事件都會呼叫。 */
        boolean mayRunUnqueued(RegisteredListener listener);
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ClassLoader CORE = Entity.class.getClassLoader();
    private static final Set<String> QUEUED = ConcurrentHashMap.newKeySet();
    /** 已經說明過可以拿掉的外掛。 */
    private static final Set<String> ANNOUNCED = ConcurrentHashMap.newKeySet();
    /** 沒有排隊、但用過 {@code BukkitScheduler} 的外掛，只用來避免重複記錄。 */
    private static final Set<String> SCHEDULED = ConcurrentHashMap.newKeySet();
    private static final Set<String> SUGGESTED = ConcurrentHashMap.newKeySet();
    private static volatile HandlerPolicy handlerPolicy;

    /** 是否載入了任何排隊的外掛。為 false 時其他入口都直接結束。 */
    private static volatile boolean active;
    /** 協調器只為了原版指令啟用，還沒有載入排隊的外掛。 */
    private static volatile boolean commandsOnly;
    /** 載入過任何外掛，不算原版指令。 */
    private static volatile boolean loaded;
    /** 區域已經開始執行。之後才第一次載入排隊外掛的話，執行中的區域沒有登記，協調器不知道它們存在。 */
    private static volatile boolean sealed;

    private PluginTiers() {}

    /**
     * 登記外掛並決定等級。
     *
     * @return 可以載入；false 代表沒有標示支援，而且設定不允許
     */
    public static boolean admit(final PluginMeta meta) {
        if (!meta.getName().equals(ExclusiveCommands.OWNER)) {
            loaded = true;
        }
        final LightConeConfig.Plugins config = LightConeConfig.get().plugins;
        if (!config.canvasApi()) {
            if (meta instanceof final PluginDescriptionFile description) {
                description.lightcone$ignoreCanvasSupported();
            } else if (meta instanceof final PaperPluginMeta paper) {
                paper.lightcone$ignoreCanvasSupported();
            }
        }
        final boolean supported = meta.isFoliaSupported();
        if (!config.allowUnsupported()) {
            return supported;
        }
        if (KnownPlugins.isBuiltIn(meta.getName()) && ANNOUNCED.add(meta.getName())) {
            LOGGER.warn("外掛 {} 的用途是讓沒有標示支援 Folia 的外掛也能執行，LightCone 已經內建這個功能，可以拿掉它。"
                + "它會換掉伺服器的排程器或改寫其他外掛，留著的話，內建的輪流執行對那些外掛不一定有效", meta.getName());
        }
        final String key = meta.getName().toLowerCase(Locale.ROOT);
        String missing = null;
        if (!config.queuedPlugins().contains(key)) {
            if (config.nativePlugins().contains(key)) {
                return true;
            }
            // 協調器沒有啟用時，執行中載入的外掛不能排隊，照它自己的標示直接執行
            missing = supported && config.queueKnown() && (active || !sealed) ? KnownPlugins.missing(key) : null;
            if (supported && missing == null) {
                return true;
            }
        }
        if (sealed && !active) {
            throw new IllegalStateException("外掛 " + meta.getName() + " 沒有標示支援區域執行緒，只能在啟動時載入，請重新啟動伺服器");
        }
        if (QUEUED.add(meta.getName()) && missing != null) {
            LOGGER.info("外掛 {} 標示支援區域執行緒，但直接執行時{}，所以改成排隊執行，和在 Paper 上一樣。想照它的標示直接執行，"
                + "可以在 config/lightcone.yml 的 plugins.native 加入 \"{}\" 後重新啟動", meta.getName(), missing, meta.getName());
        }
        commandsOnly = meta.getName().equals(ExclusiveCommands.OWNER) && (commandsOnly || !active);
        active = true;
        return true;
    }

    /** 協調器是否啟用。沒有排隊的外掛時，原版指令也會啟用它。 */
    public static boolean isActive() {
        return active;
    }

    /** 是否載入了排隊的外掛，不算原版指令。只為了外掛而做的事情用這個判斷，沒有外掛的伺服器才不會多做。 */
    public static boolean hasQueued() {
        return active && !commandsOnly;
    }

    /**
     * 有沒有程式碼能讓一個區域碰到別的區域的物品欄。Folia 打開畫面時不檢查主人在哪裡，標示支援的外掛也做得到，所以有任何外掛就要處理。
     * 只為了排隊外掛的監聽器、指令與回呼而做的事情用 {@link #hasQueued()}，標示支援的外掛才不會跟著等待。協調器沒有啟用時停不住別的區域，照
     * Folia 直接執行。
     */
    static boolean mayReachOthers() {
        return active && (loaded || !commandsOnly);
    }

    /** 第一個區域開始執行之前呼叫。 */
    public static void seal() {
        sealed = true;
    }

    /** 區域已經開始執行；false 代表伺服器還在啟動。 */
    public static boolean isSealed() {
        return sealed;
    }

    public static boolean isQueued(final Plugin plugin) {
        return active && plugin != null && QUEUED.contains(plugin.getName());
    }

    static boolean isQueuedName(final String plugin) {
        return active && QUEUED.contains(plugin);
    }

    public static boolean isQueued(final PluginMeta meta) {
        return active && meta != null && QUEUED.contains(meta.getName());
    }

    /** 外掛能不能使用 {@code BukkitScheduler}。標示支援區域執行緒的外掛也常留著這種寫法，它的同步工作照排隊的外掛執行，其餘程式碼不變。 */
    public static boolean mayUseScheduler(final Plugin plugin) {
        return active && (isQueued(plugin) || LightConeConfig.get().plugins.legacyScheduler());
    }

    /** 外掛排了同步工作。執行時和排隊的外掛一樣會存取任何區域，它的其他程式碼不受影響。 */
    public static void scheduled(final Plugin plugin) {
        if (isQueued(plugin)) {
            return;
        }
        if (SCHEDULED.add(plugin.getName())) {
            LOGGER.info("外掛 {} 標示支援區域執行緒，但仍使用 BukkitScheduler。它的同步工作會停住其他區域再執行", plugin.getName());
        }
    }

    /**
     * 擁有權檢查沒有通過，{@link NativeAccess} 也沒有取得時呼叫。
     *
     * @return 這次建議的外掛名稱；沒有外掛、已經排隊或已經說明過時是 null
     */
    public static String suggestQueued() {
        if (!active || !LightConeConfig.get().plugins.suggestQueued()) {
            return null;
        }
        final PluginMeta plugin = caller();
        if (plugin == null || isQueued(plugin) || !SUGGESTED.add(plugin.getName())) {
            return null;
        }
        LOGGER.warn("外掛 {} 標示支援區域執行緒，卻在不屬於這個位置的執行緒上存取世界，在 Folia 上也會發生同樣的錯誤。請回報給外掛作者；想先正常使用，"
            + "可以在 config/lightcone.yml 的 plugins.queued 加入 \"{}\" 後重新啟動，它會改為排隊執行", plugin.getName(), plugin.getName());
        return plugin.getName();
    }

    /** 目前的呼叫是否由排隊的外掛發出。要走訪堆疊，只能用在不常呼叫的地方。 */
    public static boolean isQueuedCaller() {
        return hasQueued() && isQueued(caller());
    }

    /**
     * 目前的呼叫是否由標示支援 Canvas 的外掛發出。Canvas 說自己和 Paper 相容，Folia 不是；只標示支援 Folia 的外掛可能靠這個
     * 判斷能不能用單一主執行緒的寫法，所以只對專門支援 Canvas 的外掛照 Canvas 回答。
     */
    public static boolean isCanvasCaller() {
        return LightConeConfig.get().plugins.canvasApi() && isCanvasSupported(caller());
    }

    static boolean isCanvasSupported(final PluginMeta meta) {
        return meta instanceof final PluginDescriptionFile description && description.lightcone$isCanvasSupported()
            || meta instanceof final PaperPluginMeta paper && paper.lightcone$isCanvasSupported();
    }

    static boolean isQueued(final RegisteredListener listener) {
        if (!QUEUED.contains(listener.getPlugin().getName())) {
            return false;
        }
        final HandlerPolicy policy = handlerPolicy;
        return policy == null || !policy.mayRunUnqueued(listener);
    }

    public static void setHandlerPolicy(final HandlerPolicy policy) {
        handlerPolicy = policy;
    }

    /** 類別所屬的外掛；不屬於任何外掛時是 {@code null}。外掛在執行期產生的類別，載入器的上層才是外掛的載入器。 */
    static PluginMeta ownerOf(final Class<?> type) {
        for (ClassLoader loader = type.getClassLoader(); loader != null && loader != CORE; loader = loader.getParent()) {
            if (loader instanceof final ConfiguredPluginClassLoader plugin) {
                return plugin.getConfiguration();
            }
        }
        return null;
    }

    /** 物件的類別不是由載入伺服器的載入器載入。每個實體每個 tick 都會呼叫。 */
    public static boolean isForeign(final Object object) {
        return object.getClass().getClassLoader() != CORE;
    }

    /** 目前的呼叫是由哪個外掛發出；不是外掛時是 {@code null}。要走訪堆疊，只能用在不常呼叫的地方。 */
    public static PluginMeta caller() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
            .map(frame -> ownerOf(frame.getDeclaringClass()))
            .filter(java.util.Objects::nonNull)
            .findFirst()
            .orElse(null));
    }
}
