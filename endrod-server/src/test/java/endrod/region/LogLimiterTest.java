package endrod.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LogLimiterTest {

    @Test
    void 紀錄數量有上限而且過一段時間會恢復() {
        final LogLimiter limiter = new LogLimiter(3, 100L);
        final long now = System.nanoTime();
        int allowed = 0;
        for (int i = 0; i < 50; ++i) {
            allowed += limiter.tryAcquire(now) ? 1 : 0;
        }
        assertEquals(3, allowed);
        assertTrue(limiter.tryAcquire(now + 100L));
    }
}
