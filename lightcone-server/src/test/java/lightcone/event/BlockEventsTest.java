package lightcone.event;

import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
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
}
