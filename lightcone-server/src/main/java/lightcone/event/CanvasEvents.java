package lightcone.event;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.config.LightConeConfig;
import lightcone.plugin.PluginTiers;
import io.canvasmc.canvas.event.EntityPortalAsyncEvent;
import io.canvasmc.canvas.event.EntityPostPortalAsyncEvent;
import io.canvasmc.canvas.event.EntityPostTeleportAsyncEvent;
import io.canvasmc.canvas.event.EntityTeleportAsyncEvent;
import io.canvasmc.canvas.event.PlayerPostRespawnAsyncEvent;
import io.canvasmc.canvas.event.PlayerRespawnAsyncEvent;
import io.canvasmc.canvas.event.PlayerSaveEvent;
import io.canvasmc.canvas.event.PlayerViewEndCreditsEvent;
import io.canvasmc.canvas.event.world.WorldUnloadAsyncEvent;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.PortalType;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

/**
 * Canvas 外掛 API 的事件。沒有外掛監聽，或 {@code plugins.canvas-api} 關閉時都不建立事件。
 *
 * <p>Canvas 在這些路徑上不觸發 Paper 的事件，所以同時監聽兩種的外掛在那裡只會收到一次通知。這裡兩種都會觸發，因此在
 * {@link #call} 與 {@link #expect} 的範圍內，監聽了同一組 Canvas 事件的外掛收不到 Paper 的事件，其他外掛照常。
 *
 * <p>這兩個範圍也是 Folia 不觸發 Paper 事件的地方。{@code events.native-plugins} 關閉時，標示支援區域執行緒的外掛和在 Folia 上
 * 一樣收不到，只通知排隊執行的外掛。
 */
public final class CanvasEvents {

    /** 事件的分組。外掛只監聽其中一組時，其他組照樣收到 Paper 的事件。 */
    public static final int NONE = 0;
    public static final int TELEPORT = 1;
    public static final int PORTAL = 2;
    public static final int RESPAWN = 4;
    public static final int UNLOAD = 8;
    /** Folia 會觸發、只有 CanvasMC 不觸發的地方。 */
    private static final int ON_FOLIA = 16;
    /** 吃下歌萊果的隨機傳送。 */
    public static final int RANDOM_TELEPORT = ON_FOLIA | TELEPORT;
    /** {@code /save-all} 與外掛呼叫 {@code World.save()} 時的 {@code WorldSaveEvent}。自動存檔時 Folia 也不觸發，屬於 {@link #NONE}。 */
    public static final int SAVE = ON_FOLIA;
    /** Folia 和 CanvasMC 都做不到的事情，所有外掛都要通知。 */
    public static final int EVERYONE = 32;

    /** 正在觸發的 Paper 事件。只認得同一個事件物件，處理函式裡再觸發的其他事件不受影響。 */
    private static final class Filter {
        private final Class<? extends Event> type;
        /** 監聽了這幾組 Canvas 事件的外掛不再收 Paper 的事件。 */
        private final int groups;
        /** 標示支援區域執行緒的外掛收得到。 */
        private final boolean natives;
        private Event event;

        private Filter(final Class<? extends Event> type, final int groups, final Event event) {
            final LightConeConfig config = LightConeConfig.get();
            this.type = type;
            this.groups = config.plugins.canvasApi() && heard(groups) ? groups : NONE; // 關閉時 Canvas 的事件不會觸發，Paper 的事件就不能少
            this.natives = config.events.nativePlugins() || (groups & EVERYONE) != 0 || (groups & ON_FOLIA) != 0 && !config.compat.likeCanvas();
            this.event = event;
        }

        private boolean admits(final Plugin plugin) {
            return (this.natives || PluginTiers.isQueued(plugin)) && !hears(plugin, this.groups);
        }

        private boolean matches(final Event event) {
            if (this.event == null && this.type.isInstance(event)) {
                this.event = event;
            }
            return this.event == event;
        }
    }

    private static final ThreadLocal<Filter> FILTER = new ThreadLocal<>();

    private CanvasEvents() {}

    private static boolean enabled() {
        return LightConeConfig.get().plugins.canvasApi();
    }

    // ───── 不重複通知 ─────

    private static HandlerList[] handlers(final int group) {
        return switch (group) {
            case TELEPORT -> new HandlerList[] {EntityTeleportAsyncEvent.getHandlerList(), EntityPostTeleportAsyncEvent.getHandlerList()};
            case PORTAL -> new HandlerList[] {EntityPortalAsyncEvent.getHandlerList(), EntityPostPortalAsyncEvent.getHandlerList()};
            case RESPAWN -> new HandlerList[] {PlayerRespawnAsyncEvent.getHandlerList(), PlayerPostRespawnAsyncEvent.getHandlerList()};
            case UNLOAD -> new HandlerList[] {WorldUnloadAsyncEvent.getHandlerList()};
            default -> new HandlerList[0];
        };
    }

    /** 專門支援 Canvas 的外掛都是標示支援的，所以不看 {@code events.native-plugins}。 */
    private static boolean any(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    private static boolean hears(final Plugin plugin, final int groups) {
        for (int rest = groups; rest != 0; rest &= rest - 1) {
            for (final HandlerList handlers : handlers(rest & -rest)) {
                for (final RegisteredListener listener : handlers.getRegisteredListeners()) {
                    if (listener.getPlugin() == plugin) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean heard(final int groups) {
        for (int rest = groups; rest != 0; rest &= rest - 1) {
            for (final HandlerList handlers : handlers(rest & -rest)) {
                if (any(handlers)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 儲存世界時的 {@code WorldSaveEvent} 屬於哪一組。伺服器啟動時的那一次，CanvasMC 也會通知。 */
    public static int saving() {
        return PluginTiers.isSealed() ? SAVE : EVERYONE;
    }

    /** 這一組的事件現在有沒有人收得到。沒有時不必為它取得執行權。 */
    public static boolean isHeard(final HandlerList handlers, final int groups) {
        if (!any(handlers)) {
            return false;
        }
        final Filter filter = new Filter(null, groups, null);
        for (final RegisteredListener listener : handlers.getRegisteredListeners()) {
            if (filter.admits(listener.getPlugin())) {
                return true;
            }
        }
        return false;
    }

    /** 這次傳送屬於哪一組。 */
    static int groupOf(final long teleportFlags) {
        if ((teleportFlags & Entity.TELEPORT_FLAG_PORTAL) != 0L) {
            return PORTAL;
        }
        if ((teleportFlags & ServerPlayer.TELEPORT_FLAGS_PLAYER_RESPAWN) != 0L) {
            return RESPAWN;
        }
        return (teleportFlags & Entity.TELEPORT_FLAG_NO_CANVAS_EVENT) != 0L ? NONE : TELEPORT;
    }

    /**
     * 觸發 Canvas 在這條路徑上沒有的 Paper 事件。
     *
     * @return 沒有被取消
     */
    public static boolean call(final Event event, final int groups) {
        return within(new Filter(null, groups, event), event::callEvent);
    }

    /** 事件由裡面的程式建立時使用，只影響第一個這種事件。 */
    public static <T> T expect(final Class<? extends Event> type, final int groups, final Supplier<T> action) {
        return within(new Filter(type, groups, null), action);
    }

    private static <T> T within(final Filter filter, final Supplier<T> action) {
        if (filter.natives && filter.groups == NONE) { // 所有監聽者都收得到
            return action.get();
        }
        final Filter previous = FILTER.get();
        FILTER.set(filter);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                FILTER.remove();
            } else {
                FILTER.set(previous);
            }
        }
    }

    /** 分派每個事件之前呼叫，選出這次要通知的監聽者。 */
    public static RegisteredListener[] select(final Event event, final RegisteredListener[] listeners) {
        if (listeners.length == 0) {
            return listeners;
        }
        final Filter filter = FILTER.get();
        if (filter == null || !filter.matches(event)) {
            return listeners;
        }
        return Arrays.stream(listeners).filter(listener -> filter.admits(listener.getPlugin())).toArray(RegisteredListener[]::new);
    }

    // ───── 傳送 ─────

    public static boolean wantsTeleports() {
        return heard(TELEPORT) && enabled();
    }

    static boolean wantsArrivals() {
        return any(EntityPostTeleportAsyncEvent.getHandlerList()) && enabled();
    }

    /**
     * 對象還在原地時觸發，早於 Paper 的事件，所以只認得 Paper 的外掛看到的是改過的目的地。
     *
     * @return 目的地；被取消時是 {@code null}
     */
    public static Location beforeTeleport(final Entity entity, final Location from, final Location to, final PlayerTeleportEvent.TeleportCause cause) {
        if (!any(EntityTeleportAsyncEvent.getHandlerList())) {
            return to;
        }
        final EntityTeleportAsyncEvent event = new EntityTeleportAsyncEvent(entity.getBukkitEntity(), from.clone(), to.clone(), cause);
        if (!event.callEvent()) {
            return null;
        }
        final Location chosen = event.getTo().clone();
        if (chosen.getWorld() == null) {
            chosen.setWorld(to.getWorld());
        }
        return chosen;
    }

    /** 對象已經放到目的地，等待結果的外掛也收到通知之後呼叫。那時又被傳到別的區域的話就不觸發，和 Canvas 相同。 */
    public static void arrived(final Entity entity, final Location from, final Location to, final PlayerTeleportEvent.TeleportCause cause) {
        if (wantsArrivals() && !entity.isRemoved() && TickThread.isTickThreadFor(entity)) {
            new EntityPostTeleportAsyncEvent(entity.getBukkitEntity(), from.clone(), to.clone(), cause).callEvent();
        }
    }

    /** 隨機傳送前的位置；沒有外掛要知道時是 {@code null}。Canvas 在這條路徑只觸發抵達之後的事件。 */
    public static Location departure(final Entity entity) {
        return wantsArrivals() ? entity.getBukkitEntity().getLocation() : null;
    }

    /**
     * 隨機傳送完成之後呼叫。
     *
     * @return 對象是否仍屬於目前的區域；不成立時不可以再操作
     */
    public static boolean arrivedRandomly(final Entity entity, final Location from, final PlayerTeleportEvent.TeleportCause cause) {
        if (from == null) {
            return true;
        }
        arrived(entity, from, entity.getBukkitEntity().getLocation(), cause);
        return TravelEvents.intact(entity);
    }

    /**
     * 接在原本的收尾之後觸發抵達的事件。
     *
     * <p>玩家以外的實體跨區域傳送後會換成新的物件，Canvas 檢查的卻是留在原地的舊物件，所以目的地屬於別的區域時不觸發。
     *
     * @param origin 出發時的物件
     */
    record Arrival(Consumer<Entity> next, Entity origin, Location from, Location to, PlayerTeleportEvent.TeleportCause cause) implements TravelEvents.Completion {
        @Override
        public void accept(final Entity entity) {
            if (this.next != null) {
                this.next.accept(entity);
            }
            if (entity == this.origin || TickThread.isTickThreadFor(this.origin)) {
                arrived(entity, this.from, this.to, this.cause);
            }
        }

        @Override
        public void failed() {
            TravelEvents.failed(this.next);
        }
    }

    /** Canvas 從這個距離開始，把一次走出區域的移動改成傳送。 */
    private static final double RESCUE_DISTANCE_SQR = 30.0 * 30.0;

    /**
     * 不受碰撞影響的實體，一次移動會離開目前的區域。Canvas 這時改用傳送，所以有傳送前的事件；這裡仍照原本的方式走過去。
     *
     * <p>其他實體在 Canvas 上碰到區域邊界就停住，沒有事件，所以不可以呼叫。
     *
     * @return 這次移動已經作廢：被取消、改了目的地，或處理函式移動了實體
     */
    public static boolean leaveRegion(final Entity entity, final Vec3 movement) {
        if (movement.lengthSqr() < RESCUE_DISTANCE_SQR || entity.isVehicle() || entity.isPassenger() || !wantsTeleports()) {
            return false;
        }
        final Vec3 start = entity.position();
        final Location from = entity.getBukkitEntity().getLocation();
        final Location planned = from.clone().add(movement.x, movement.y, movement.z);
        final Location to = beforeTeleport(entity, from, planned, PlayerTeleportEvent.TeleportCause.UNKNOWN);
        if (to == null || !TravelEvents.intact(entity) || !entity.isAlive()) {
            return true;
        }
        if (to.equals(planned)) {
            return entity.isVehicle() || entity.isPassenger() || !entity.position().equals(start);
        }
        entity.teleportAsync(((CraftWorld)to.getWorld()).getHandle(), CraftLocation.toVec3(to), to.getYaw(), to.getPitch(), null,
            PlayerTeleportEvent.TeleportCause.UNKNOWN, Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_NO_EVENT,
            new Arrival(null, entity, from, to, PlayerTeleportEvent.TeleportCause.UNKNOWN));
        return true;
    }

    // ───── 傳送門 ─────

    public static boolean wantsPortals() {
        return heard(PORTAL) && enabled();
    }

    /**
     * 對象還在門裡、還沒開始找目的地時觸發。外掛只能換世界，不能指定座標。
     *
     * @return 目的地的世界；被取消，或處理函式讓對象不能再過門時是 {@code null}
     */
    public static ServerLevel beforePortal(final Entity entity, final ServerLevel to, final PortalType type) {
        final ServerLevel origin = (ServerLevel)entity.level();
        if (!any(EntityPortalAsyncEvent.getHandlerList()) || !enabled() || !origin.isAllowedToEnterPortal(to)) {
            return to;
        }
        final EntityPortalAsyncEvent event = new EntityPortalAsyncEvent(entity.getBukkitEntity(), origin.getWorld(), to.getWorld(), type);
        if (!event.callEvent() || event.getTo() == null) {
            return null;
        }
        final ServerLevel chosen = ((CraftWorld)event.getTo()).getHandle();
        return TravelEvents.intact(entity) && entity.level() == origin && !chosen.lightcone$state.isClosed()
            && origin.isAllowedToEnterPortal(chosen) && entity.canPortalAsync(chosen, true) ? chosen : null;
    }

    /**
     * 過門之後的收尾；沒有外掛要知道時是 {@code null}。玩家以外的實體換世界後是新的物件，和傳送一樣不觸發。
     */
    public static Consumer<Entity> afterPortal(final Entity origin, final PortalType type) {
        if (!any(EntityPostPortalAsyncEvent.getHandlerList()) || !enabled()) {
            return null;
        }
        final ServerLevel from = (ServerLevel)origin.level();
        return entity -> {
            if (!entity.isRemoved() && TickThread.isTickThreadFor(entity) && (entity == origin || TickThread.isTickThreadFor(origin))) {
                new EntityPostPortalAsyncEvent(entity.getBukkitEntity(), from.getWorld(), entity.level().getWorld(), type).callEvent();
            }
        };
    }

    // ───── 片尾與重生 ─────

    public static boolean wantsCredits() {
        return any(PlayerViewEndCreditsEvent.getHandlerList()) && enabled();
    }

    /**
     * 玩家進入返回傳送門，還在終界裡時觸發。
     *
     * @param usual 沒有外掛干涉時會不會播放
     * @return 要不要播放
     */
    static boolean credits(final ServerPlayer player, final boolean usual) {
        final PlayerViewEndCreditsEvent event = new PlayerViewEndCreditsEvent(player.getBukkitEntity(), usual);
        event.callEvent();
        return event.willShowCredits();
    }

    public static boolean wantsRespawns() {
        return heard(RESPAWN) && enabled();
    }

    /** 重生點的種類。{@code anchor} 只有死亡後真的用到重生錨時才成立。 */
    public record Respawn(boolean bed, boolean anchor, boolean missingBlock, PlayerRespawnEvent.RespawnReason reason) {

        /**
         * 玩家已經離開原本的世界，還沒放進重生點時呼叫。座標與世界仍是離開之前的。
         *
         * @return 重生的位置；外掛沒有改時就是 {@code planned} 這個物件
         */
        public Location choose(final ServerPlayer player, final Location planned) {
            if (!any(PlayerRespawnAsyncEvent.getHandlerList()) || !enabled()) {
                return planned;
            }
            final PlayerRespawnAsyncEvent event = new PlayerRespawnAsyncEvent(
                player.getBukkitEntity(), planned.clone(), this.bed, this.anchor, this.missingBlock, this.reason);
            event.callEvent();
            final Location chosen = event.getRespawnLocation();
            return chosen.equals(planned) ? planned : chosen.clone();
        }

        /** 重生完成，其他收尾也做完之後呼叫。 */
        public void finished(final ServerPlayer player, final Location actual) {
            if (any(PlayerPostRespawnAsyncEvent.getHandlerList()) && enabled() && !player.isRemoved() && TickThread.isTickThreadFor(player)) {
                new PlayerPostRespawnAsyncEvent(
                    player.getBukkitEntity(), actual.clone(), this.bed, this.anchor, this.missingBlock, this.reason).callEvent();
            }
        }
    }

    // ───── 卸載世界 ─────

    /**
     * 只在 {@code unloadWorldAsync} 觸發。只懂 Paper 的外掛改收 {@code WorldUnloadEvent}，否則會留著已經卸載的世界。
     *
     * @return 有沒有外掛取消
     */
    public static boolean refusesUnload(final World world) {
        if (enabled() && any(WorldUnloadAsyncEvent.getHandlerList()) && !new WorldUnloadAsyncEvent(world).callEvent()) {
            return true;
        }
        return !call(new WorldUnloadEvent(world), UNLOAD);
    }

    // ───── 存檔 ─────

    public static boolean wantsSaves() {
        return any(PlayerSaveEvent.getHandlerList()) && enabled();
    }

    /**
     * 玩家的資料存好之後呼叫。離線時會有兩次，和 Canvas 相同：離線流程中的存檔是 {@code false}，移出世界與名單之後是 {@code true}。
     */
    public static void saved(final ServerPlayer player, final boolean quit) {
        new PlayerSaveEvent(player.getBukkitEntity(), quit).callEvent();
    }
}
