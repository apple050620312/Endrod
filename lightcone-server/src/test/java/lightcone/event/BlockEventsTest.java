package lightcone.event;

import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockReceiveGameEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 沒有監聽者時，方塊事件的跳過條件必須成立。 */
class BlockEventsTest {

    @Test
    void noListenerMeansInsideBlockEventIsNotHeard() {
        assertEquals(0, EntityInsideBlockEvent.getHandlerList().getRegisteredListeners().length);
    }

    @Test
    void noListenerMeansPhysicsEventIsNotHeard() {
        assertEquals(0, BlockPhysicsEvent.getHandlerList().getRegisteredListeners().length);
    }

    @Test
    void noListenerMeansInteractAndFluidEventsAreNotHeard() {
        assertEquals(0, EntityInteractEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, BlockFromToEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, FluidLevelChangeEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, LeavesDecayEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, BlockCanBuildEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, BlockReceiveGameEvent.getHandlerList().getRegisteredListeners().length);
        assertEquals(0, GenericGameEvent.getHandlerList().getRegisteredListeners().length);
    }
}
