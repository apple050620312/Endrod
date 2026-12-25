package lightcone.event;

import com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import org.bukkit.event.entity.EntityPoseChangeEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleBlockCollisionEvent;
import org.bukkit.event.vehicle.VehicleCollisionEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
