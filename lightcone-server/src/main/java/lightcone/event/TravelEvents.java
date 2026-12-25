package lightcone.event;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.event.entity.EntityTeleportEndGatewayEvent;
import com.destroystokyo.paper.event.player.PlayerTeleportEndGatewayEvent;
import lightcone.config.LightConeConfig;
import lightcone.plugin.PluginContext;
import lightcone.plugin.PluginTiers;
import io.papermc.paper.entity.TeleportFlag;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndGatewayBlock;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.CraftEndGateway;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.bukkit.craftbukkit.util.CraftVector;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.event.entity.EntityPortalExitEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.util.Vector;

/**
 * 傳送與換世界的事件。都在擁有對象的區域觸發，而且傳送事件觸發時對象還在原地，取消就等於什麼都沒發生。
 *
 * <p>處理函式可能把對象移到別的區域。觸發之後要繼續操作對象時，一律先用 {@link #intact} 確認。
 */
public final class TravelEvents {

    /** 傳送旗標中，從這個位元開始放用戶端要自己保留的速度。 */
    private static final int VELOCITY_SHIFT = 42;
    private static final long VELOCITY_MASK = (long)Relative.pack(Relative.DELTA) << VELOCITY_SHIFT;

    private TravelEvents() {}

    /** 有沒有外掛要收這個事件。只用在 Folia 不觸發的地方，所以 {@code events.native-plugins} 關閉時只算排隊執行的外掛。 */
    public static boolean heard(final HandlerList handlers) {
        final RegisteredListener[] listeners = handlers.getRegisteredListeners();
        if (listeners.length == 0 || LightConeConfig.get().events.nativePlugins()) {
            return listeners.length != 0;
        }
        for (final RegisteredListener listener : listeners) {
            if (PluginTiers.isQueued(listener.getPlugin())) {
                return true;
            }
        }
        return false;
    }

    /** 這次傳送要不要先觸發事件。同步傳送在更早的地方就觸發過了。 */
    public static boolean wanted(final Entity entity, final long teleportFlags) {
        return (teleportFlags & (Entity.TELEPORT_FLAG_SYNC | Entity.TELEPORT_FLAG_NO_EVENT)) == 0L
            && ((teleportFlags & Entity.TELEPORT_FLAG_NO_PAPER_EVENT) == 0L && heard(entity) || wantedByCanvas(teleportFlags));
    }

    private static boolean wantedByCanvas(final long teleportFlags) {
        return (teleportFlags & (Entity.TELEPORT_FLAG_NO_CANVAS_EVENT | Entity.TELEPORT_FLAG_PORTAL)) == 0L && CanvasEvents.wantsTeleports();
    }

    /**
     * 有玩家正在離線處理的途中。這時不能再交給別的區域：目的地可能馬上放下他，兩邊就會同時處理同一個玩家，他也會一直留在名單上。
     * 單一主執行緒的伺服器要等區塊載入後才會傳送，那時玩家已經離開，結果同樣是失敗。
     */
    public static boolean isLeaving(final Entity entity) {
        if (entity instanceof final ServerPlayer player && player.hasDisconnected()) {
            return true;
        }
        for (final Entity passenger : entity.getPassengers()) {
            if (isLeaving(passenger)) {
                return true;
            }
        }
        return false;
    }

    private static boolean heard(final Entity entity) {
        if (entity instanceof ServerPlayer
            ? heard(PlayerTeleportEvent.getHandlerList())
            : heard(EntityTeleportEvent.getHandlerList()) || entity.portalProcess != null && heard(EntityPortalExitEvent.getHandlerList())) {
            return true;
        }
        for (final Entity passenger : entity.getPassengers()) {
            if (heard(passenger)) {
                return true;
            }
        }
        return false;
    }

    // ───── 保留速度 ─────

    /**
     * 伺服器不知道玩家實際的速度，所以要保留時必須告訴用戶端自己保留。
     *
     * <p>只取速度的部分。指令的 {@code ~ ~ ~} 還會帶著相對的座標與朝向，那些在傳送之前就算成絕對值了；留著的話，
     * {@link #sendPosition} 會再加一次，玩家剛放進目的地就被移到兩倍座標的地方，可能已經是別的區域。
     */
    public static long keepVelocity(final Set<Relative> relatives) {
        return (long)Relative.pack(relatives) << VELOCITY_SHIFT & VELOCITY_MASK;
    }

    public static Set<Relative> relatives(final TeleportFlag... flags) {
        final Set<Relative> relatives = EnumSet.noneOf(Relative.class);
        for (final TeleportFlag flag : flags) {
            if (flag instanceof final TeleportFlag.Relative relative) {
                relatives.add(CraftEntity.deltaRelativeToNMS(relative));
            }
        }
        return relatives;
    }

    /** 沒有要求保留的方向歸零。 */
    public static Vec3 velocity(final Entity entity, final Location to, final Set<Relative> relatives) {
        return relatives.isEmpty() ? Vec3.ZERO : PositionMoveRotation.calculateAbsolute(
            PositionMoveRotation.of(entity), new PositionMoveRotation(CraftLocation.toVec3(to), Vec3.ZERO, to.getYaw(), to.getPitch()), relatives
        ).deltaMovement();
    }

    /**
     * 指令要求的相對傳送。用戶端的位置與視角通常比伺服器新，改送絕對值會把畫面拉回去，所以封包照指令原本的寫法送；
     * 伺服器這邊一律用已經算好的 {@code to}。
     */
    public record Request(PositionMoveRotation to, PositionMoveRotation change, Set<Relative> relatives) {
        /** 事件可能改了目的地，或這次傳送沒有成功；這時不是原本的那一次。 */
        private boolean matches(final Vec3 pos, final float yRot, final float xRot) {
            return this.to.position().equals(pos) && this.to.yRot() == yRot && this.to.xRot() == xRot;
        }
    }

    /** 把已經設定好的位置、方向與速度送給用戶端。 */
    public static void sendPosition(final ServerPlayer player, final Vec3 pos, final long teleportFlags) {
        final Vec3 velocity = player.getDeltaMovement();
        final Request request = player.lightcone$teleportRequest;
        player.lightcone$teleportRequest = null;
        if (request != null && request.matches(pos, player.getYRot(), player.getXRot())) {
            player.connection.lightcone$internalTeleport(
                new PositionMoveRotation(pos, velocity, player.getYRot(), player.getXRot()), Set.of(), request.change(), request.relatives());
            return;
        }
        if ((teleportFlags & VELOCITY_MASK) == 0L) {
            player.connection.internalTeleport(new PositionMoveRotation(pos, velocity, player.getYRot(), player.getXRot()), Set.of());
            return;
        }
        final Set<Relative> kept = Relative.unpack((int)((teleportFlags & VELOCITY_MASK) >>> VELOCITY_SHIFT));
        player.connection.internalTeleport(new PositionMoveRotation(pos, new Vec3(
            kept.contains(Relative.DELTA_X) ? 0.0 : velocity.x,
            kept.contains(Relative.DELTA_Y) ? 0.0 : velocity.y,
            kept.contains(Relative.DELTA_Z) ? 0.0 : velocity.z
        ), player.getYRot(), player.getXRot()), kept);
        player.setDeltaMovement(velocity);
    }

    // ───── 傳送 ─────

    /**
     * 觸發事件，沒有被取消就傳送到事件決定的目的地。
     *
     * @param portal 對象正在穿過的傳送門；沒有時是 {@code null}
     * @return 是否會傳送；{@code false} 時對象留在原地，{@code complete} 不會執行
     */
    public static boolean teleport(
        final Entity entity, final ServerLevel destination, final Vec3 pos, final Float yaw, final Float pitch, final Vec3 velocity,
        final PlayerTeleportEvent.TeleportCause cause, final long teleportFlags, final Consumer<Entity> complete, final PortalProcessor portal
    ) {
        final Location planned = new Location(destination.getWorld(), pos.x, pos.y, pos.z,
            yaw == null ? entity.getYRot() : yaw, pitch == null ? entity.getXRot() : pitch);
        final boolean canvas = wantedByCanvas(teleportFlags);
        final Location departure = canvas ? entity.getBukkitEntity().getLocation() : null;
        final Location aimed = canvas ? CanvasEvents.beforeTeleport(entity, departure, planned, cause) : planned;
        if (aimed == null) {
            return false;
        }
        if (canvas && !(intact(entity) && entity.isAlive() && !(entity instanceof final LivingEntity living && living.isSleeping())
            && ServerLevel.isInSpawnableBounds(BlockPos.containing(aimed.getX(), aimed.getY(), aimed.getZ())))) {
            if ((teleportFlags & Entity.TELEPORT_FLAG_STRICT) != 0L) {
                throw new IllegalStateException("Teleport validation failed. Did an event change the entity state?");
            }
            return false;
        }
        final boolean paper = (teleportFlags & Entity.TELEPORT_FLAG_NO_PAPER_EVENT) == 0L;
        final int group = CanvasEvents.groupOf(teleportFlags);
        final Target target = paper ? fire(entity, aimed, velocity, cause, portal, group) : new Target(aimed, velocity);
        if (target == null) {
            return false;
        }
        final Location to = target.location();
        if (paper) {
            for (final Entity passenger : entity.getPassengers()) {
                if (!firePassenger(entity, passenger, entity, to, cause, group)) {
                    return false;
                }
            }
        }
        if (!intact(entity)) {
            return false;
        }
        final boolean changed = !to.equals(planned);
        final ServerLevel world = ((CraftWorld)to.getWorld()).getHandle();
        // 外掛指定的地方不一定已經載入，速度也不再沿用
        final long flags = Entity.TELEPORT_FLAG_NO_EVENT | teleportFlags & (Entity.TELEPORT_FLAG_PORTAL | Entity.TELEPORT_FLAG_NO_CANVAS_EVENT)
            | (changed ? teleportFlags & ~VELOCITY_MASK | Entity.TELEPORT_FLAG_LOAD_CHUNK : teleportFlags);
        return entity.teleportAsync(
            world, CraftLocation.toVec3(to), changed ? Float.valueOf(to.getYaw()) : yaw, changed ? Float.valueOf(to.getPitch()) : pitch,
            target.velocity(), cause, flags, canvas ? new CanvasEvents.Arrival(complete, entity, departure, to, cause) : complete
        );
    }

    /** 只觸發 Paper 的事件，不傳送。@return 外掛決定的目的地；被取消，或處理函式把對象移走時是 {@code null} */
    static Location ask(final ServerPlayer player, final Location planned, final PlayerTeleportEvent.TeleportCause cause, final int group) {
        final Target target = fire(player, planned, null, cause, null, group);
        return target == null || !intact(player) ? null : target.location();
    }

    /** @param velocity {@code null} 代表維持原本的速度 */
    private record Target(Location location, Vec3 velocity) {}

    /** @return 被取消時是 {@code null} */
    private static Target fire(
        final Entity entity, final Location planned, final Vec3 plannedVelocity, final PlayerTeleportEvent.TeleportCause cause, final PortalProcessor portal,
        final int group
    ) {
        if (entity instanceof ServerPlayer ? !heard(PlayerTeleportEvent.getHandlerList())
            : !heard(EntityTeleportEvent.getHandlerList()) && (portal == null || !heard(EntityPortalExitEvent.getHandlerList()))) {
            return new Target(planned, plannedVelocity);
        }
        final org.bukkit.entity.Entity bukkit = entity.getBukkitEntity();
        final Location from = bukkit.getLocation();
        final TheEndGatewayBlockEntity gateway = gateway(entity, portal);
        if (entity instanceof final ServerPlayer player) {
            final PlayerTeleportEvent event = gateway == null
                ? new PlayerTeleportEvent(player.getBukkitEntity(), from, planned.clone(), cause)
                : new PlayerTeleportEndGatewayEvent(player.getBukkitEntity(), from, planned.clone(), new CraftEndGateway(bukkit.getWorld(), gateway, true));
            if (!CanvasEvents.call(event, group) || event.getTo() == null) {
                return null;
            }
            return new Target(event.getTo(), event.getTo().equals(planned) ? plannedVelocity : Vec3.ZERO);
        }

        final EntityTeleportEvent event = gateway == null
            ? new EntityTeleportEvent(bukkit, from, planned.clone())
            : new EntityTeleportEndGatewayEvent(bukkit, from, planned.clone(), new CraftEndGateway(bukkit.getWorld(), gateway, true));
        if (!CanvasEvents.call(event, group) || event.getTo() == null || !intact(entity)) {
            return null;
        }
        final Location to = event.getTo();
        final Vec3 velocity = to.equals(planned) ? plannedVelocity : Vec3.ZERO;
        if (portal == null || !heard(EntityPortalExitEvent.getHandlerList())) {
            return new Target(to, velocity);
        }
        final Vector before = bukkit.getVelocity();
        final Vector after = velocity == null ? before.clone() : CraftVector.toBukkit(velocity);
        final EntityPortalExitEvent exit = new EntityPortalExitEvent(bukkit, bukkit.getLocation(), to.clone(), before, after.clone());
        if (!CanvasEvents.call(exit, group) || exit.getTo() == null) {
            // 取消只會還原座標與速度，仍然會換世界
            final Location back = exit.getFrom().clone();
            back.setWorld(to.getWorld());
            return new Target(back, CraftVector.toVec3(exit.getBefore()));
        }
        return new Target(exit.getTo(), after.equals(exit.getAfter()) ? velocity : CraftVector.toVec3(exit.getAfter()));
    }

    /**
     * 乘客最後會坐回載具上，所以事件改的座標沒有作用；換世界時被取消的乘客則留在原地。
     *
     * @return {@code false} 代表整組已經不在目前的區域，不可以再操作
     */
    private static boolean firePassenger(
        final Entity root, final Entity passenger, final Entity vehicle, final Location vehicleTo, final PlayerTeleportEvent.TeleportCause cause,
        final int group
    ) {
        if (!intact(root)) {
            return false;
        }
        if (passenger.getVehicle() != vehicle) {
            return true; // 前面的處理函式讓他下車了，不會跟著傳送
        }
        final Vec3 offset = passenger.position().subtract(vehicle.position());
        final Location to = vehicleTo.clone().add(offset.x, offset.y, offset.z);
        to.setYaw(vehicleTo.getYaw() + passenger.getYRot() - vehicle.getYRot());
        to.setPitch(vehicleTo.getPitch() + passenger.getXRot() - vehicle.getXRot());
        if (fire(passenger, to, null, cause, passenger.portalProcess, group) == null) {
            if (!intact(root)) {
                return false;
            }
            if (passenger.getVehicle() == vehicle && vehicle.level().getWorld() != vehicleTo.getWorld()) {
                passenger.stopRiding(true);
            }
            return true;
        }
        for (final Entity next : passenger.getPassengers()) {
            if (!firePassenger(root, next, passenger, to, cause, group)) {
                return false;
            }
        }
        return true;
    }

    private static TheEndGatewayBlockEntity gateway(final Entity entity, final PortalProcessor portal) {
        return portal != null
            && portal.isSamePortal((EndGatewayBlock)Blocks.END_GATEWAY)
            && TickThread.isTickThreadFor(entity.level(), portal.getEntryPosition())
            && entity.level().getBlockEntity(portal.getEntryPosition()) instanceof final TheEndGatewayBlockEntity gateway ? gateway : null;
    }

    /** 移動事件被取消，放回原本的位置。這不算傳送，不觸發 Paper 的事件；Canvas 把它當成傳送。 */
    public static void putBack(final ServerPlayer player, final Location from) {
        if (!intact(player)) {
            return;
        }
        player.teleportAsync(
            ((CraftWorld)from.getWorld()).getHandle(), CraftLocation.toVec3(from), from.getYaw(), from.getPitch(), Vec3.ZERO,
            PlayerTeleportEvent.TeleportCause.PLUGIN,
            Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS | Entity.TELEPORT_FLAG_NO_PAPER_EVENT, null
        );
    }

    /** 移動事件改了目的地。這不是外掛呼叫的傳送，不能成功時留在原地，不可以丟出例外。 */
    public static void redirect(final ServerPlayer player, final Location to) {
        to.checkFinite();
        player.teleportAsync(
            ((CraftWorld)to.getWorld()).getHandle(), CraftLocation.toVec3(to), to.getYaw(), to.getPitch(), Vec3.ZERO, PlayerTeleportEvent.TeleportCause.PLUGIN,
            Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS, null
        );
    }

    // ───── 到達之後 ─────

    /** 對象已經放進新的世界、乘客也坐好之後呼叫。 */
    public static void changedWorld(final List<Entity.EntityTreeNode> entities, final ServerLevel from, final long teleportFlags) {
        if (!heard(PlayerChangedWorldEvent.getHandlerList())) {
            return;
        }
        for (final Entity.EntityTreeNode node : entities) {
            if (node.root instanceof final ServerPlayer player) {
                CanvasEvents.call(new PlayerChangedWorldEvent(player.getBukkitEntity(), from.getWorld()), CanvasEvents.groupOf(teleportFlags));
            }
        }
    }

    /** 事件之後的收尾。等待結果的外掛一定要收到通知，所以對象已經不在也要執行。 */
    public static void complete(final Entity entity, final Consumer<Entity> complete) {
        if (PluginContext.inPluginCode() || TickThread.isTickThreadFor(entity)
            || !entity.getBukkitEntity().taskScheduler.schedule(complete, complete, 1L)) {
            complete.accept(entity);
        }
    }

    /** 傳送延後執行，最後卻沒有成功。 */
    public interface Completion extends Consumer<Entity> {
        void failed();
    }

    /** 只有直接等待結果的呼叫端需要知道；其他收尾工作在失敗時本來就不執行。 */
    public static void failed(final Consumer<Entity> complete) {
        if (complete instanceof final Completion completion) {
            completion.failed();
        }
    }

    /** 整組都要離開了，還在找目的地的流程一律作廢。 */
    public static void forget(final Entity entity) {
        entity.lightcone$travel = null;
        for (final Entity passenger : entity.getIndirectPassengers()) {
            passenger.lightcone$travel = null;
        }
    }

    /**
     * 處理函式執行之後，整組實體是否仍屬於目前的區域。不成立時只能放棄：這裡已經不在外掛程式碼內，
     * 操作別的區域的實體會丟例外，讓整個區域停止。
     *
     * <p>處理函式常讓玩家離開載具，這不影響傳送，所以不檢查載具關係有沒有變。
     */
    public static boolean intact(final Entity entity) {
        if (!owned(entity)) {
            return false;
        }
        for (final Entity passenger : entity.getIndirectPassengers()) {
            if (!owned(passenger)) {
                return false;
            }
        }
        return true;
    }

    private static boolean owned(final Entity entity) {
        if (entity.isRemoved()) {
            return false;
        }
        if (PluginContext.inPluginCode()) {
            TickThread.ensureTickThread(entity, "Cannot move entity after event"); // 會取得區域；衝突時由相容層處理
            return true;
        }
        return TickThread.isTickThreadFor(entity);
    }
}
