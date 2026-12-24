package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityUnleashEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkPopulateEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;

/**
 * 區塊開始與停止完整載入時會通知外掛。每一步都在取出之前先取得權杖，做完就歸還。
 *
 * <p>做到一半才等權杖的話，持有權杖的外掛這時剛好同步取得同一個區塊，會等這一步做完，兩邊就一直互等。還沒取出的步驟則由
 * 正在等的外掛自己做完，和所有程式碼都在同一條執行緒上依序執行相同。
 *
 * <p>一個工作單位可能連續做很多個區塊，也可能是在等另一個區塊時順便做，所以不留到工作單位結束。
 *
 * <p>持有權杖的外掛也可能用別的方法等這個區域載入很多區塊，協調器看不到這種關係。所以只在這一步真的會通知外掛時才等：
 * 大部分的區塊沒有實體，不可以為了用不到的實體事件等待。
 */
public final class ChunkSteps {

    private static final ActionHold.Events LOAD_EVENTS = ActionHold.events(ChunkLoadEvent.getHandlerList(), EntitiesLoadEvent.getHandlerList());
    private static final ActionHold.Events POPULATE_EVENTS = ActionHold.events(ChunkPopulateEvent.getHandlerList());
    private static final ActionHold.Events UNLOAD_EVENTS = ActionHold.events(ChunkUnloadEvent.getHandlerList(), EntitiesUnloadEvent.getHandlerList());
    private static final ActionHold.Events ENTITY_LOAD_EVENTS = ActionHold.events(
        EntityAddToWorldEvent.getHandlerList(), EntityRemoveFromWorldEvent.getHandlerList(), PlayerTrackEntityEvent.getHandlerList()
    );
    private static final ActionHold.Events ENTITY_UNLOAD_EVENTS = ActionHold.events(
        EntityRemoveFromWorldEvent.getHandlerList(), PlayerUntrackEntityEvent.getHandlerList(), InventoryCloseEvent.getHandlerList(),
        EntityRemoveEvent.getHandlerList(), EntityUnleashEvent.getHandlerList()
    );

    private ChunkSteps() {}

    /**
     * 開始或停止完整載入之前呼叫，其他狀態變更不會通知外掛。
     *
     * @param loads 開始完整載入
     * @param hasEntities 區塊裡有沒有實體
     * @return 做完要呼叫 {@link #done}
     */
    public static boolean beforeStatusChange(final ServerLevel world, final LevelChunk chunk, final boolean loads, final boolean hasEntities) {
        if (!loads) {
            return ActionHold.beforeStep(UNLOAD_EVENTS) || hasEntities && ActionHold.beforeStep(ENTITY_UNLOAD_EVENTS);
        }
        return ActionHold.beforeStep(LOAD_EVENTS)
            || hasEntities && ActionHold.beforeStep(ENTITY_LOAD_EVENTS)
            || chunk.needsDecoration && ActionHold.beforeStep(PluginCalls.hasQueuedOwner(world.getWorld().getPopulators()) ? ActionHold.ANY : POPULATE_EVENTS);
    }

    public static void done() {
        ActionHold.afterStep();
    }

    /**
     * 整個卸下一批區塊，開始移除實體之前呼叫。這時區塊已經設成未載入，同步取得它的外掛會等這一批做完，途中不可以等外掛：
     * 外掛替實體排的工作要在實體離開時收到通知，留到 {@link #endUnload} 才執行。
     */
    public static void beginUnload() {
        if (PluginTiers.isActive()) {
            PluginContext.current().leaving = new ArrayList<>();
        }
    }

    /** 這一批都卸完、鎖都放開之後呼叫。 */
    public static void endUnload() {
        final PluginContext context = PluginContext.current();
        final List<Runnable> leaving = context.leaving;
        context.leaving = null;
        if (leaving != null) {
            leaving.forEach(Runnable::run);
        }
    }

    /** @return 會留到 {@link #endUnload} 才執行；false 代表呼叫者要當場執行 */
    public static boolean notifyLater(final Runnable notify) {
        return Thread.currentThread() instanceof final TickThread thread && thread.lightcone$plugins.leaving != null && thread.lightcone$plugins.leaving.add(notify);
    }
}
