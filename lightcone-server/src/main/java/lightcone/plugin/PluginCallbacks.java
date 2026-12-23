package lightcone.plugin;

import io.papermc.paper.plugin.configuration.PluginMeta;
import net.kyori.adventure.resource.ResourcePackCallback;

/** 外掛實作介面、交給核心之後反覆呼叫的物件，例如自訂生物 AI 與聊天點擊。 */
public final class PluginCallbacks {

    private PluginCallbacks() {}

    /**
     * 查出物件是哪個排隊的外掛的，在外掛交出物件的當下呼叫一次並留著。
     *
     * @return 不需要排隊時是 {@code null}
     */
    public static PluginMeta queuedOwner(final Object callback) {
        if (!PluginTiers.hasQueued()) {
            return null;
        }
        final PluginMeta declared = PluginTiers.ownerOf(callback.getClass());
        // 方法參照與共用函式庫的類別不屬於外掛，改看是誰呼叫的
        final PluginMeta owner = declared == null ? PluginTiers.caller() : declared;
        return PluginTiers.isQueued(owner) ? owner : null;
    }

    /** 資源包的回覆會在玩家的區域執行。 */
    public static ResourcePackCallback queued(final ResourcePackCallback callback) {
        final PluginMeta owner = queuedOwner(callback);
        return owner == null ? callback : (id, status, audience) -> run(owner, () -> callback.packEventReceived(id, status, audience));
    }

    /** 排隊執行一次。{@code owner} 是 {@code null} 時直接執行。 */
    public static void run(final PluginMeta owner, final Runnable callback) {
        final PluginCalls.Scope queued = PluginCalls.enter(owner);
        try {
            callback.run();
        } finally {
            PluginCalls.exit(queued);
        }
    }
}
