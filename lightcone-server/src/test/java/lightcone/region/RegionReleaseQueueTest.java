package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Test;

class RegionReleaseQueueTest {

    private static final long MILLIS = 1_000_000L;

    private static LongArrayList section() {
        return LongArrayList.of(0L);
    }

    @Test
    void 延遲比重試間隔短時不會晚處理() {
        final RegionReleaseQueue queue = new RegionReleaseQueue(1, 2); // 100 毫秒
        queue.add(0, 0);
        final long due = System.nanoTime() + 101L * MILLIS;
        assertEquals(1, queue.dueSections(section().iterator(), due).size());
        // 重新計算期限後，再加入新的區塊
        assertEquals(1, queue.dueChunks(0L, due).size());
        queue.add(1, 0);
        queue.remove(0, 0);
        assertEquals(1, queue.dueSections(section().iterator(), System.nanoTime() + 101L * MILLIS).size());
    }

    @Test
    void 還沒到期就不處理() {
        final RegionReleaseQueue queue = new RegionReleaseQueue(1, 60);
        queue.add(0, 0);
        assertTrue(queue.dueSections(section().iterator(), System.nanoTime()).isEmpty());
        assertEquals(1, queue.dueSections(section().iterator(), System.nanoTime() + 3_001L * MILLIS).size());
        queue.remove(0, 0);
        assertTrue(queue.isEmpty());
    }
}
