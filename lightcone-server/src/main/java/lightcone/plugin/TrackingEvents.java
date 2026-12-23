package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;

/**
 * 玩家開始與停止看到實體的事件。實體加入或移出世界時會當場觸發，這時多半在某個操作中途，例如投擲器已經放出掉落物、還沒
 * 扣掉物品。在這裡等權杖的話，別的外掛會看到做到一半的狀態，所以需要等待時留到操作結束後的安全點。
 *
 * <p>開始看到的事件可以取消，因此連同送給玩家的封包一起延後；停止看到的事件不能取消，封包仍然當場送出，只延後通知。
 * 沒有排隊的外掛監聽，或已經持有權杖時，都和原本一樣當場處理。
 */
public final class TrackingEvents {

    private static final ActionHold.Events EVENTS = ActionHold.events(PlayerTrackEntityEvent.getHandlerList(), PlayerUntrackEntityEvent.getHandlerList());

    record Untracked(ServerPlayer player, Entity entity) {}

    private TrackingEvents() {}

    /** @return 已經留到安全點；呼叫者不可以現在讓玩家看到這個實體 */
    public static boolean deferPairing(final ChunkMap.TrackedEntity tracker) {
        if (!PluginTiers.hasQueued() || !mayWait()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        if (context.untracked.isEmpty() && !isQueued(PlayerTrackEntityEvent.getHandlerList())) {
            return false;
        }
        context.unpaired.add(tracker); // 前面還有停止看到的事件時也要排在它後面
        return true;
    }

    /** @return 已經留到安全點；呼叫者不可以現在觸發事件 */
    public static boolean deferUntrack(final ServerPlayer player, final Entity entity) {
        if (!PluginTiers.hasQueued()) {
            return false;
        }
        if (mayWait() && isQueued(PlayerUntrackEntityEvent.getHandlerList())) {
            PluginContext.current().untracked.add(new Untracked(player, entity));
            return true;
        }
        finishUntracked();
        return false;
    }

    /**
     * 當場觸發這兩種事件之前呼叫。同一個實體先停止看到、再開始看到時，外掛收到的順序才不會相反。只會在已經持有權杖，
     * 或追蹤階段輪到這個實體、可以等待的時候執行到。
     */
    public static void finishUntracked() {
        if (!PluginTiers.hasQueued() || !(Thread.currentThread() instanceof final TickThread thread)) {
            return;
        }
        for (Untracked next; (next = thread.lightcone$plugins.untracked.poll()) != null; ) {
            new PlayerUntrackEntityEvent(next.player().getBukkitEntity(), next.entity().getBukkitEntity()).callEvent();
        }
    }

    /**
     * 操作結束後、歸還權杖之前呼叫：處理這個操作留下的事件。沒有留下時只檢查兩個佇列。
     *
     * @return 處理過：下一個要處理的對象可能已經被移走
     */
    public static boolean finish() {
        if (!PluginTiers.hasQueued() || !(Thread.currentThread() instanceof final TickThread thread)) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.untracked.isEmpty() && context.unpaired.isEmpty() || context.depth != 0 || context.areaLocks != 0) {
            return false;
        }
        ActionHold.beforeAction(EVENTS); // 先等完再判斷誰看得到，之後的事件都不必再等
        RegionAccess.returnHome();
        finishUntracked();
        for (ChunkMap.TrackedEntity next; (next = context.unpaired.poll()) != null; ) {
            next.lightcone$pairLate();
        }
        return true;
    }

    /** 工作單位結束。正常情況都已經處理完；沒有處理到的實體，由下一個 tick 的追蹤階段補上。 */
    static void clear(final PluginContext context) {
        context.untracked.clear();
        for (ChunkMap.TrackedEntity next; (next = context.unpaired.poll()) != null; ) {
            next.lightcone$forgetMissed();
        }
    }

    /** 現在通知排隊的外掛會不會等待。沒有在工作單位內時沒有安全點，只能當場處理。 */
    private static boolean mayWait() {
        if (!(Thread.currentThread() instanceof final TickThread thread)) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        return context.depth == 0 && context.inUnit && !PluginCalls.GATE.hasToken();
    }

    private static boolean isQueued(final HandlerList handlers) {
        for (final RegisteredListener listener : handlers.getRegisteredListeners()) {
            if (PluginTiers.isQueued(listener)) {
                return true;
            }
        }
        return false;
    }
}
