package lightcone.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.util.KeepAlive;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 時間都是假的，步驟和 {@code ServerCommonPacketListenerImpl.keepConnectionAlive} 相同。 */
class LenientKeepAliveTest {

    private final KeepAlive keepAlive = new KeepAlive();

    @Test
    void timesOutAfterThirtySecondsWithoutAnyResponse() {
        for (int second = 0; second < 30; ++second) {
            assertFalse(this.send(second), "第 " + second + " 秒");
        }
        assertTrue(this.send(30));
    }

    /** 區域每 5 秒才執行一次，玩家的回應也要等它執行才讀得到。 */
    @Test
    void 區域落後的時間不算在玩家頭上() {
        for (int turn = 0; turn < 30; ++turn) {
            assertFalse(this.send(turn * 5), "第 " + turn + " 次");
        }
        assertTrue(this.send(30 * 5));
    }

    @Test
    void 每秒最多確認一次() {
        final long start = TimeUnit.SECONDS.toNanos(100L);
        this.keepAlive.lastKeepAliveTx = start;
        assertFalse(LenientKeepAlive.isDue(this.keepAlive, start + TimeUnit.MILLISECONDS.toNanos(999L)));
        assertTrue(LenientKeepAlive.isDue(this.keepAlive, start + TimeUnit.MILLISECONDS.toNanos(1000L)));
        assertFalse(LenientKeepAlive.isDue(this.keepAlive, start + TimeUnit.MILLISECONDS.toNanos(1500L)));
        assertTrue(LenientKeepAlive.isDue(this.keepAlive, start + TimeUnit.MILLISECONDS.toNanos(2000L)));
    }

    @Test
    void anyPendingResponseRestartsTheTimeout() {
        for (int second = 0; second <= 29; ++second) {
            assertFalse(this.send(second));
        }
        assertTrue(this.receive(14, 29.5));
        assertTrue(this.keepAlive.pendingKeepAlives.isEmpty());
        for (int second = 30; second < 60; ++second) {
            assertFalse(this.send(second), "第 " + second + " 秒");
        }
        assertTrue(this.send(60));
    }

    @Test
    void ignoresDuplicatesAndUnknownNumbers() {
        assertFalse(this.receive(7, 0.0));
        this.send(0);
        this.send(1);
        this.send(2);
        assertFalse(this.receive(99, 2.1));
        assertEquals(3, this.keepAlive.pendingKeepAlives.size(), "不認得的編號不可以清掉等待中的");
        assertTrue(this.receive(1, 2.5));
        final int latency = this.keepAlive.pingCalculator5s.getAvgLatencyMS();
        assertEquals(1500, latency);
        assertFalse(this.receive(1, 2.6));
        assertFalse(this.receive(0, 2.6));
        assertFalse(this.receive(2, 2.6));
        assertEquals(latency, this.keepAlive.pingCalculator5s.getAvgLatencyMS());
    }

    /** 每個回應都晚 3 秒，超過送出的間隔。 */
    @Test
    void keepsSlowConnections() {
        int updates = 0;
        for (int second = 0; second <= 120; ++second) {
            assertFalse(this.send(second), "第 " + second + " 秒");
            if (second >= 3 && this.receive(second - 3, second)) {
                ++updates;
            }
        }
        assertTrue(updates > 25, () -> "只更新了延遲幾次");
        assertEquals(3000, this.keepAlive.pingCalculator5s.getAvgLatencyMS());
    }

    /** @return 是否逾時 */
    private boolean send(final int second) {
        this.keepAlive.lastKeepAliveTx = TimeUnit.SECONDS.toNanos(second - 1L);
        assertTrue(LenientKeepAlive.isDue(this.keepAlive, TimeUnit.SECONDS.toNanos(second)));
        if (LenientKeepAlive.isTimedOut(this.keepAlive, 30_000L)) {
            return true;
        }
        assertEquals(second, LenientKeepAlive.next(this.keepAlive, second));
        return false;
    }

    private boolean receive(final int id, final double second) {
        return LenientKeepAlive.receive(this.keepAlive, id, (long)(second * 1.0E9));
    }
}
