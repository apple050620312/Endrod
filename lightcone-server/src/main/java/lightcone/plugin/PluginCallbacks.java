package lightcone.plugin;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.function.Predicate;
import lightcone.config.LightConeConfig;
import net.kyori.adventure.resource.ResourcePackCallback;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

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

    /** 外掛繼承核心類別的物件，由核心反覆呼叫。核心自己的類別立刻返回，可以在每次建立物件時呼叫。 */
    public static PluginMeta subclassOwner(final Object object) {
        if (!PluginTiers.hasQueued() || !PluginTiers.isForeign(object)) {
            return null;
        }
        final PluginMeta owner = PluginTiers.ownerOf(object.getClass());
        return PluginTiers.isQueued(owner) ? owner : null;
    }

    /** 選單本身、每一格與每一格的容器，第一個由排隊的外掛載入的類別。 */
    public static PluginMeta menuOwner(final AbstractContainerMenu menu) {
        PluginMeta owner = subclassOwner(menu);
        Container last = null;
        for (int i = 0, size = menu.slots.size(); owner == null && i < size; ++i) {
            final Slot slot = menu.slots.get(i);
            owner = subclassOwner(slot);
            if (owner == null && slot.container != last && slot.container != null) {
                last = slot.container;
                owner = subclassOwner(last);
            }
        }
        return owner;
    }

    // ───── 配方的自訂條件 ─────

    /** 有配方帶著排隊外掛的條件。登記之後不會變回 false：移除配方時不值得重新計算。 */
    private static volatile boolean recipeConditions;

    /** 核心尋找配方時才呼叫的條件，必須在外掛登記配方的當下包裝。 */
    public static Predicate<ItemStack> recipeCondition(final Object declared, final Predicate<ItemStack> condition) {
        final PluginMeta owner = queuedOwner(declared);
        if (owner == null && !LightConeConfig.get().plugins.borrowRegions()) {
            return condition;
        }
        if (owner != null) {
            recipeConditions = true;
        }
        return stack -> {
            final PluginCalls.Scope queued = PluginCalls.enter(owner);
            try {
                return condition.test(stack);
            } finally {
                PluginCalls.leave(queued);
            }
        };
    }

    /** 尋找配方可能執行到排隊的外掛。會尋找配方的動作要在讀取物品之前先取得權杖，否則等待期間物品可能被改掉。 */
    public static boolean hasRecipeConditions() {
        return recipeConditions;
    }

    /** 這個動作除了觸發事件之外還會尋找配方。 */
    public static ActionHold.Events withRecipes(final ActionHold.Events events) {
        return recipeConditions ? ActionHold.ANY : events;
    }

    /** 資源包的回覆會在玩家的區域執行。 */
    public static ResourcePackCallback queued(final ResourcePackCallback callback) {
        final PluginMeta owner = queuedOwner(callback);
        return owner == null && !LightConeConfig.get().plugins.borrowRegions() ? callback : (id, status, audience) -> run(owner, () -> callback.packEventReceived(id, status, audience));
    }

    /** 排隊執行一次。{@code owner} 是 {@code null} 時直接執行。 */
    public static void run(final PluginMeta owner, final Runnable callback) {
        final PluginCalls.Scope queued = PluginCalls.enter(owner);
        try {
            callback.run();
        } finally {
            PluginCalls.leave(queued);
        }
    }
}
