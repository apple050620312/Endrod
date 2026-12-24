package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import lightcone.config.TestWorlds;
import net.minecraft.world.level.saveddata.WanderingTraderData;
import org.junit.jupiter.api.Test;

class SpawnTimersTest {

    @Test
    void theWholeWorldSharesOneByDefault() {
        final SpawnTimers shared = new SpawnTimers();
        assertSame(shared, SpawnTimers.of(TestWorlds.world(), shared));
    }

    @Test
    void mergingKeepsTheLongerDelay() {
        final SpawnTimers into = timers(5, 40, 7);
        into.merge(timers(10, 30, 7));
        assertEquals(10, into.cat);
        assertEquals(40, into.patrol);
        assertEquals(7, into.phantom);
    }

    @Test
    void splittingKeepsTheDelaysAndRestartsTheTrader() {
        final SpawnTimers from = timers(1, 2, 3);
        from.trader = 100;
        from.traderData = new WanderingTraderData();
        final SpawnTimers into = new SpawnTimers();
        into.split(from);
        assertEquals(1, into.cat);
        assertEquals(2, into.patrol);
        assertEquals(3, into.phantom);
        assertEquals(Integer.MIN_VALUE, into.trader);
        assertNull(into.traderData);
    }

    private static SpawnTimers timers(final int cat, final int patrol, final int phantom) {
        final SpawnTimers ret = new SpawnTimers();
        ret.cat = cat;
        ret.patrol = patrol;
        ret.phantom = phantom;
        return ret;
    }
}
