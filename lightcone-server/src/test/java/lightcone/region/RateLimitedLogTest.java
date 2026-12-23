package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class RateLimitedLogTest {

    @Test
    void 同一類訊息在間隔內只輸出一次並回報略過次數() {
        final RateLimitedLog log = new RateLimitedLog(10L, TimeUnit.NANOSECONDS);
        assertEquals(0L, log.acquire("a", 100L));
        assertEquals(-1L, log.acquire("a", 101L));
        assertEquals(-1L, log.acquire("a", 109L));
        assertEquals(0L, log.acquire("b", 109L), "不同種類各自計算");
        assertEquals(2L, log.acquire("a", 110L));
        assertEquals(-1L, log.acquire("a", 111L));
        assertEquals(1L, log.acquire("a", 500L));
    }

    @Test
    void 時間值溢位時仍正確比較() {
        final RateLimitedLog log = new RateLimitedLog(10L, TimeUnit.NANOSECONDS);
        assertEquals(0L, log.acquire("a", Long.MAX_VALUE - 3L));
        assertEquals(-1L, log.acquire("a", Long.MIN_VALUE));
        assertEquals(1L, log.acquire("a", Long.MIN_VALUE + 10L));
    }
}
