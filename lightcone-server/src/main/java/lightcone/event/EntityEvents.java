package lightcone.event;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.craftbukkit.util.CraftVector;
import org.bukkit.event.entity.EntityPoseChangeEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleBlockCollisionEvent;
import org.bukkit.event.vehicle.VehicleCollisionEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.bukkit.util.Vector;
import org.jspecify.annotations.Nullable;

/**
 * 實體相關的事件。沒有外掛監聽時不建立事件，結果和觸發後沒有人取消、也沒有人改數值相同。
 *
 * <p>{@code EntityPushedByEntityAttackEvent} 與兩個 {@code EntityKnockbackByEntityEvent} 都沒有自己的處理函式清單，
 * 分別和 Paper 的 {@code EntityKnockbackEvent}、舊的 {@code EntityKnockbackEvent} 共用。
 * {@code VehicleEntityCollisionEvent} 與 {@code VehicleBlockCollisionEvent} 共用 {@code VehicleCollisionEvent} 的清單。
 */
public final class EntityEvents {

    private EntityEvents() {}

    private static boolean heard(final org.bukkit.event.HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    /** 姿勢改變。這個事件不能取消，沒有人監聽時姿勢照樣改。 */
    public static void poseChanged(final Entity entity, final Pose pose) {
        if (!heard(EntityPoseChangeEvent.getHandlerList())) {
            return;
        }
        entity.level().getCraftServer().getPluginManager().callEvent(
            new EntityPoseChangeEvent(entity.getBukkitEntity(), org.bukkit.entity.Pose.values()[pose.ordinal()])
        );
    }

    /**
     * 被另一個實體推動。
     *
     * @return 要加上的速度；取消時是 null
     */
    public static @Nullable Vector pushedBy(final Entity entity, final Entity pushingEntity, final double xa, final double ya, final double za) {
        final Vector delta = new Vector(xa, ya, za);
        if (!heard(io.papermc.paper.event.entity.EntityKnockbackEvent.getHandlerList())) {
            return delta;
        }
        final io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent event = new io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent(
            entity.getBukkitEntity(),
            io.papermc.paper.event.entity.EntityKnockbackEvent.Cause.PUSH,
            pushingEntity.getBukkitEntity(),
            delta
        );
        return event.callEvent() ? event.getKnockback() : null;
    }

    /** 舊的與 Paper 的擊退事件是否有人監聽。任一清單有人，兩種事件都要照舊觸發。 */
    public static boolean knockbackHeard() {
        return heard(org.bukkit.event.entity.EntityKnockbackEvent.getHandlerList())
            || heard(io.papermc.paper.event.entity.EntityKnockbackEvent.getHandlerList());
    }

    /**
     * 擊退。沒有人監聽時直接沿用原本的向量。
     *
     * @return 要套用的擊退；取消時是 null
     */
    public static @Nullable Vec3 knockback(
        final CraftLivingEntity entity,
        final net.minecraft.world.entity.Entity pusher,
        final net.minecraft.world.entity.Entity attacker,
        final io.papermc.paper.event.entity.EntityKnockbackEvent.Cause cause,
        final double force,
        final Vec3 knockback
    ) {
        if (!knockbackHeard()) {
            return knockback;
        }
        final io.papermc.paper.event.entity.EntityKnockbackEvent event = CraftEventFactory.callEntityKnockbackEvent(entity, pusher, attacker, cause, force, knockback);
        return event.isCancelled() ? null : CraftVector.toVec3(event.getKnockback());
    }

    /**
     * 玩家速度改變。{@code reported} 是事件裡看到的速度，和呼叫端原本傳入的相同。
     *
     * @return 事件被取消
     */
    public static boolean playerVelocityCancelled(final ServerPlayer entity, final Vector reported) {
        if (!heard(PlayerVelocityEvent.getHandlerList())) {
            return false;
        }
        final org.bukkit.entity.Player player = (org.bukkit.entity.Player) entity.getBukkitEntity();
        final PlayerVelocityEvent event = new PlayerVelocityEvent(player, reported.clone());
        entity.level().getCraftServer().getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return true;
        }
        if (!reported.equals(event.getVelocity())) {
            player.setVelocity(event.getVelocity());
        }
        return false;
    }

    /** 載具撞到實體。沒有人監聽時視為沒有取消。 */
    public static boolean vehicleHitsEntity(final Entity vehicle, final Entity entity) {
        if (!heard(VehicleCollisionEvent.getHandlerList())) {
            return true;
        }
        return new VehicleEntityCollisionEvent((org.bukkit.entity.Vehicle) vehicle.getBukkitEntity(), entity.getBukkitEntity()).callEvent();
    }

    /** 載具每個 tick 的更新。不能取消。 */
    public static void vehicleUpdated(final org.bukkit.entity.Vehicle vehicle) {
        if (!heard(VehicleUpdateEvent.getHandlerList())) {
            return;
        }
        new VehicleUpdateEvent(vehicle).callEvent();
    }

    /** 載具移動。不能取消。 */
    public static void vehicleMoved(final org.bukkit.entity.Vehicle vehicle, final Location from, final Location to) {
        if (!heard(VehicleMoveEvent.getHandlerList())) {
            return;
        }
        new VehicleMoveEvent(vehicle, from, to).callEvent();
    }

    public static boolean vehicleMoveHeard() {
        return heard(VehicleMoveEvent.getHandlerList());
    }

    /** 載具撞到方塊。不能取消。 */
    public static void vehicleHitBlock(final org.bukkit.entity.Vehicle vehicle, final org.bukkit.block.Block block, final Vec3 originalMovement) {
        if (!heard(VehicleCollisionEvent.getHandlerList())) {
            return;
        }
        new VehicleBlockCollisionEvent(vehicle, block, CraftVector.toBukkit(originalMovement)).callEvent();
    }

    public static boolean vehicleCollisionHeard() {
        return heard(VehicleCollisionEvent.getHandlerList());
    }
}
