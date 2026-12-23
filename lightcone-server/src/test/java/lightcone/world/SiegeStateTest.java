package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class SiegeStateTest {

    private static final class FakeWorld implements SiegeState.World {
        private final List<Consumer<SiegeState.Target>> searches = new ArrayList<>();
        private final List<Integer> spawnTicks = new ArrayList<>();
        private int tick;

        @Override
        public void search(final Consumer<SiegeState.Target> found) {
            this.searches.add(found);
        }

        @Override
        public void spawnZombie(final int x, final int y, final int z) {
            assertEquals(List.of(1, 2, 3), List.of(x, y, z));
            this.spawnTicks.add(this.tick);
        }
    }

    private static final SiegeState.Target VILLAGE = new SiegeState.Target(1, 2, 3, true);

    private static void run(final SiegeState siege, final FakeWorld world, final int ticks) {
        for (int i = 0; i < ticks; ++i) {
            world.tick++;
            siege.tick(world);
        }
    }

    @Test
    void spawnsTwentyZombiesEveryThirdTick() {
        final SiegeState siege = new SiegeState();
        final FakeWorld world = new FakeWorld();
        siege.roll(true);
        run(siege, world, 5);
        assertEquals(1, world.searches.size(), "上一次搜尋還沒有結果時，不可以再送一次");
        world.searches.getFirst().accept(VILLAGE);
        run(siege, world, 200);

        assertEquals(20, world.spawnTicks.size());
        assertEquals(6, world.spawnTicks.getFirst());
        for (int i = 1; i < 20; ++i) {
            assertEquals(3, world.spawnTicks.get(i) - world.spawnTicks.get(i - 1));
        }
        assertFalse(siege.isActive());
    }

    @Test
    void keepsSearchingUntilVillageFound() {
        final SiegeState siege = new SiegeState();
        final FakeWorld world = new FakeWorld();
        siege.roll(true);
        for (int i = 0; i < 10; ++i) {
            run(siege, world, 1);
            world.searches.getLast().accept(null);
        }
        assertEquals(10, world.searches.size());
        assertTrue(siege.isActive());
    }

    @Test
    void villageWithoutSpaceUsesUpTheNight() {
        final SiegeState siege = new SiegeState();
        final FakeWorld world = new FakeWorld();
        siege.roll(true);
        run(siege, world, 1);
        world.searches.getFirst().accept(new SiegeState.Target(1, 2, 3, false));
        run(siege, world, 100);
        assertEquals(1, world.searches.size());
        assertEquals(0, world.spawnTicks.size());
    }

    @Test
    void ignoresSearchFromPreviousNight() {
        final SiegeState siege = new SiegeState();
        final FakeWorld world = new FakeWorld();
        siege.roll(true);
        run(siege, world, 1);
        siege.stop();
        world.searches.getFirst().accept(VILLAGE);
        run(siege, world, 100);
        assertEquals(0, world.spawnTicks.size());

        siege.roll(true);
        run(siege, world, 1);
        assertEquals(2, world.searches.size());
    }
}
