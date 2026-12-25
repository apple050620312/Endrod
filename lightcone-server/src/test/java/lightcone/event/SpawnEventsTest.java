package lightcone.event;

import com.destroystokyo.paper.event.entity.PhantomPreSpawnEvent;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import com.destroystokyo.paper.event.entity.PreSpawnerSpawnEvent;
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
}
