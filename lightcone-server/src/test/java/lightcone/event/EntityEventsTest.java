package lightcone.event;

import com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import org.bukkit.event.entity.EntityCombustByBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.EntityToggleSwimEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.event.entity.EntityPoseChangeEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import com.destroystokyo.paper.event.entity.EntityJumpEvent;
import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import io.papermc.paper.event.player.PlayerFailMoveEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleBlockCollisionEvent;
import org.bukkit.event.vehicle.VehicleCollisionEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 沒有監聽者時，實體事件的跳過條件必須成立，共用清單也不能看錯。 */
class EntityEventsTest {

    @Test
    void noListenerMeansHotEntityEventsAreNotHeard() {
        assertEquals(0, EntityPoseChangeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityKnockbackEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, org.bukkit.event.entity.EntityKnockbackEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerVelocityEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, VehicleCollisionEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, VehicleUpdateEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, VehicleMoveEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(EntityEvents.knockbackHeard());
        assertFalse(EntityEvents.vehicleCollisionHeard());
        assertFalse(EntityEvents.vehicleMoveHeard());
        assertEquals(0, EntityJumpEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityEquipmentChangedEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityPortalEnterEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityCombustEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityTargetEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerArmorChangeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerMoveEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerJumpEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerFailMoveEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityExhaustionEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, FoodLevelChangeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityToggleSwimEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityToggleGlideEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(EntityEvents.playerMoveHeard());
        assertFalse(EntityEvents.playerJumpHeard());
        assertFalse(EntityEvents.failMoveHeard());
        assertFalse(EntityEvents.combustHeard());
        assertFalse(EntityEvents.targetHeard());
    }

    @Test
    void combustAndTargetSubclassesShareTheParentHandlerList() {
        assertSame(EntityCombustEvent.getHandlerList(), EntityCombustByBlockEvent.getHandlerList());
        assertSame(EntityCombustEvent.getHandlerList(), EntityCombustByEntityEvent.getHandlerList());
        assertSame(EntityTargetEvent.getHandlerList(), EntityTargetLivingEntityEvent.getHandlerList());
        assertNotSame(PlayerMoveEvent.getHandlerList(), PlayerTeleportEvent.getHandlerList());
    }

    @Test
    void knockbackSubclassesShareTheParentHandlerList() {
        assertSame(EntityKnockbackEvent.getHandlerList(), EntityPushedByEntityAttackEvent.getHandlerList());
        assertSame(EntityKnockbackEvent.getHandlerList(), EntityKnockbackByEntityEvent.getHandlerList());
        assertSame(
            org.bukkit.event.entity.EntityKnockbackEvent.getHandlerList(),
            org.bukkit.event.entity.EntityKnockbackByEntityEvent.getHandlerList()
        );
    }

    @Test
    void vehicleCollisionsShareTheParentHandlerList() {
        assertSame(VehicleCollisionEvent.getHandlerList(), VehicleEntityCollisionEvent.getHandlerList());
        assertSame(VehicleCollisionEvent.getHandlerList(), VehicleBlockCollisionEvent.getHandlerList());
    }
}
