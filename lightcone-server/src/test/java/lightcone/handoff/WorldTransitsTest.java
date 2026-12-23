package lightcone.handoff;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorldTransitsTest {

    @Test
    void limitsChunkLoadsPerTick() {
        final WorldTransits transits = new WorldTransits();
        for (int tick = 0; tick < 3; ++tick) {
            transits.tickGlobal();
            int taken = 0;
            for (int i = 0; i < HandoffConfig.CHUNK_LOADS_PER_WORLD * 2; ++i) {
                if (transits.takeLoad()) {
                    ++taken;
                }
            }
            assertEquals(HandoffConfig.CHUNK_LOADS_PER_WORLD, taken);
        }
        assertEquals(HandoffConfig.CHUNK_LOADS_PER_WORLD * 3L, transits.chunkLoads.sum());
    }
}
