package lightcone.parallel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CostModelTest {

    private static final ParallelConfig CONFIG = new ParallelConfig(4, 3, 200_000L, 500_000L);

    @Test
    void 總量低於門檻時整批當成一包() {
        assertEquals(499, CONFIG.chunkSize(1_000, 499));
        assertEquals(1, CONFIG.chunkSize(1_000, 1));
    }

    @Test
    void 達到門檻後依目標耗時決定每包項目數() {
        assertEquals(200, CONFIG.chunkSize(1_000, 500));
        assertEquals(2, CONFIG.chunkSize(100_000, 1_000));
    }

    @Test
    void 單項成本超過目標時每包一個() {
        assertEquals(1, CONFIG.chunkSize(5_000_000, 10));
    }

    @Test
    void 每包項目數不超過總數() {
        ParallelConfig largeChunks = new ParallelConfig(4, 3, 10_000_000L, 1_000L);
        assertEquals(100, largeChunks.chunkSize(100, 100));
    }

    @Test
    void 估計值會往實測值收斂() {
        WorkKind kind = new WorkKind("test", 100);
        for (int i = 0; i < 100; i++) {
            kind.record(10_000_000L, 1_000);
        }
        assertEquals(10_000, kind.estimatedNanosPerItem(), 100);
        for (int i = 0; i < 100; i++) {
            kind.record(100_000L, 1_000);
        }
        assertEquals(100, kind.estimatedNanosPerItem(), 1);
    }

    @Test
    void 單次離群值不會讓估計暴增() {
        WorkKind kind = new WorkKind("test", 1_000);
        kind.record(1_000_000_000L, 1);
        assertTrue(kind.estimatedNanosPerItem() < 2_000);
    }

    @Test
    void 量到零之後仍能回升() {
        WorkKind kind = new WorkKind("test", 1_000);
        for (int i = 0; i < 1_000; i++) {
            kind.record(0, 1);
        }
        for (int i = 0; i < 100; i++) {
            kind.record(1_000, 1);
        }
        assertEquals(1_000, kind.estimatedNanosPerItem(), 10);
    }

    @Test
    void 不合理的設定會被拒絕() {
        assertThrows(IllegalArgumentException.class, () -> new ParallelConfig(-1, 1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ParallelConfig(1, 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ParallelConfig(1, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new ParallelConfig(1, 1, 1, -1));
        assertThrows(IllegalArgumentException.class, () -> new WorkKind("test", 0));
        assertThrows(IllegalArgumentException.class, () -> new WorkKind("test", Double.NaN));
    }
}
