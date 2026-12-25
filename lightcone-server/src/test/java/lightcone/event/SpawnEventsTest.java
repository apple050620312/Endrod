package lightcone.event;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityPathfindEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.destroystokyo.paper.event.entity.ExperienceOrbMergeEvent;
import com.destroystokyo.paper.event.entity.PhantomPreSpawnEvent;
import com.destroystokyo.paper.event.entity.PlayerNaturallySpawnCreaturesEvent;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import com.destroystokyo.paper.event.entity.PreSpawnerSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 沒有監聽者時，生怪路徑必須看成沒有人取消。 */
class SpawnEventsTest {

    @Test
    void noListenerMeansTheEventIsNotHeard() {
        assertEquals(0, PreCreatureSpawnEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(SpawnEvents.preCreatureHeard());
    }

    @Test
    void spawnerEventSharesTheCreatureSpawnHandlerList() {
        assertSame(PreCreatureSpawnEvent.getHandlerList(), PreSpawnerSpawnEvent.getHandlerList());
    }

    @Test
    void phantomEventSharesTheCreatureSpawnHandlerList() {
        assertSame(PreCreatureSpawnEvent.getHandlerList(), PhantomPreSpawnEvent.getHandlerList());
    }

    @Test
    void spawnEventsShareTheEntitySpawnHandlerList() throws Exception {
        assertSame(EntitySpawnEvent.getHandlerList(), CreatureSpawnEvent.class.getMethod("getHandlerList").invoke(null));
        assertSame(EntitySpawnEvent.getHandlerList(), ItemSpawnEvent.class.getMethod("getHandlerList").invoke(null));
        assertSame(EntitySpawnEvent.getHandlerList(), ProjectileLaunchEvent.class.getMethod("getHandlerList").invoke(null));
        assertEquals(0, EntitySpawnEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(SpawnEvents.entitySpawnHeard());
    }

    @Test
    void noListenerMeansWorldAddEventsAreNotHeard() {
        assertEquals(0, VehicleCreateEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, LightningStrikeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityAddToWorldEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, ExperienceOrbMergeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, PlayerNaturallySpawnCreaturesEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(SpawnEvents.vehicleCreateHeard());
        assertFalse(SpawnEvents.lightningStrikeHeard());
        assertFalse(SpawnEvents.addToWorldHeard());
        assertFalse(SpawnEvents.orbMergeHeard());
        assertFalse(SpawnEvents.naturallySpawnHeard());
        assertEquals(0, EntityRemoveFromWorldEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, EntityPathfindEvent.getHandlerList().getRegisteredListeners().length);
        assertFalse(SpawnEvents.removeFromWorldHeard());
        assertFalse(SpawnEvents.pathfindHeard());
    }
}
