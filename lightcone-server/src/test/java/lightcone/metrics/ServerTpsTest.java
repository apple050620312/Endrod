package lightcone.metrics;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerTpsTest {

    private static final long SECOND = 1_000_000_000L;

    /** 以固定間隔推進全域區域與玩家，玩家每隔幾個全域 tick 才得到一個 tick。 */
    private static long run(final ServerTps server, final long from, final int globalTicks, final List<TickMeter> players, final int... every) {
        long now = from;
        for (int i = 0; i < globalTicks; ++i) {
            for (int k = 0; k < every.length; ++k) {
                if (i % every[k] == 0) {
                    players.get(k).tick(now);
                }
            }
            server.tick(now, players);
            now += SECOND / 20;
        }
        return now;
    }

    @Test
    void 剛啟動時回傳20() {
        assertEquals(20.0, new ServerTps().average(60));
    }

    @Test
    void 啟動花的時間不算落後() {
        final ServerTps server = new ServerTps();
        run(server, 160 * SECOND, 20 * 5, List.of());
        assertEquals(20.0, server.average(60), 1.0E-6);
    }

    @Test
    void 沒有玩家時使用全域區域的TPS() {
        final ServerTps server = new ServerTps();
        run(server, 0L, 20 * 30, List.of());
        assertEquals(20.0, server.average(60), 1.0E-6);
    }

    @Test
    void 有玩家時只看玩家得到的tick() {
        final ServerTps server = new ServerTps();
        final List<TickMeter> players = List.of(new TickMeter(0L), new TickMeter(0L));
        run(server, 0L, 20 * 90, players, 1, 2);
        assertEquals(15.0, server.average(60), 1.0E-6);
    }

    @Test
    void 剛加入的玩家不影響平均() {
        final ServerTps server = new ServerTps();
        final List<TickMeter> players = List.of(new TickMeter(0L), new TickMeter(10 * SECOND - 1L));
        run(server, 0L, 20 * 10 + 1, players, 1);
        assertEquals(20.0, server.average(60), 1.0E-6);
    }

    @Test
    void 全域區域卡住的期間也會計入() {
        final ServerTps server = new ServerTps();
        final List<TickMeter> players = List.of(new TickMeter(0L));
        final long stalled = run(server, 0L, 20 * 10, players, 1);
        // 所有區域一起停 10 秒，之後恢復
        run(server, stalled + 10 * SECOND, 20 * 10, players, 1);
        assertEquals(20.0 * 20 / 30, server.average(60), 0.8);
    }

    @Test
    void 超出視窗的取樣不列入() {
        final ServerTps server = new ServerTps();
        final List<TickMeter> players = List.of(new TickMeter(0L));
        final long now = run(server, 0L, 20 * 1_000, players, 4);
        run(server, now, 20 * 100, players, 1);
        assertEquals(20.0, server.average(60), 1.0E-6);
        assertEquals((5.0 * 800 + 20.0 * 100) / 900, server.average(900), 0.05);
        assertEquals(server.average(900), server.average(5_000));
    }

    @Test
    void 耗時是各玩家所在區域的平均() {
        final TickMeter fast = new TickMeter(0L);
        final TickMeter slow = new TickMeter(0L);
        final TickMeter unknown = new TickMeter(0L);
        fast.tick(0L, 10_000_000L);
        slow.tick(0L, 40_000_000L);
        unknown.tick(0L, 0L);
        assertEquals(25_000_000L, ServerTps.busyNanos(List.of(fast, slow, unknown), 7L));
        assertEquals(7L, ServerTps.busyNanos(List.of(unknown), 7L));
        assertEquals(7L, ServerTps.busyNanos(List.of(), 7L));
    }
}
