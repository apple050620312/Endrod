package lightcone.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThreadBudgetTest {

    @Test
    void 至少一條而且一定留下核心給其他工作() {
        assertEquals(1, ThreadBudget.tickThreads(1));
        for (int cores = 2; cores <= 256; ++cores) {
            final int threads = ThreadBudget.tickThreads(cores);
            assertTrue(threads >= 1 && threads < cores, "cores=" + cores);
            assertTrue(threads >= ThreadBudget.tickThreads(cores - 1), "cores=" + cores);
        }
    }

    @Test
    void 常見核心數() {
        assertEquals(3, ThreadBudget.tickThreads(4));
        assertEquals(6, ThreadBudget.tickThreads(8));
        assertEquals(12, ThreadBudget.tickThreads(16));
        assertEquals(48, ThreadBudget.tickThreads(64));
    }

    @Test
    void turnedOffCountsLikeFolia() {
        assertEquals(1, ThreadBudget.tickThreads(4, false));
        assertEquals(1, ThreadBudget.tickThreads(8, false));
        assertEquals(1, ThreadBudget.tickThreads(12, false));
        assertEquals(2, ThreadBudget.tickThreads(16, false));
        assertEquals(8, ThreadBudget.tickThreads(64, false));
    }
}
