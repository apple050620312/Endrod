package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 排隊的外掛看到的 tick：連續的操作裡不變，不倒退，也不比這個 tick 的同步工作先前進。 */
class PluginTickTest {

    @BeforeEach
    void start() throws Exception {
        active(true);
        PluginTick.start(10);
        PluginTick.advance();
    }

    @AfterEach
    void stop() throws Exception {
        PluginTick.start(0);
        PluginTick.advance();
        active(false);
    }

    private static void active(final boolean value) throws Exception {
        final var field = PluginTiers.class.getDeclaredField("active");
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    /** 在一個工作單位裡執行；{@code global} 是全域區域，其他是一般區域。 */
    private static <T> T unit(final boolean global, final Callable<T> body) throws Exception {
        final FutureTask<T> task = new FutureTask<>(() -> {
            RegionAccess.beginRegion(null, new Object());
            if (!global) {
                final var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
                unsafe.setAccessible(true);
                PluginContext.current().home = (ThreadedRegion)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(ThreadedRegion.class);
            }
            try {
                return body.call();
            } finally {
                RegionAccess.safepoint();
                RegionAccess.endRegion();
            }
        });
        new TickThread(task, "PluginTickTest").start();
        return task.get(10L, TimeUnit.SECONDS);
    }

    /** 觸發一次事件，回傳處理函式看到的 tick。 */
    private static int event() {
        final PluginCalls.Scope scope = PluginCalls.begin("外掛", false);
        try {
            return PluginTick.get();
        } finally {
            PluginCalls.exit(scope);
        }
    }

    private static void nextTick(final int tick) {
        PluginTick.start(tick);
        PluginTick.advance();
    }

    @Test
    void staysTheSameWhileOneHandlerRuns() throws Exception {
        assertEquals(List.of(10, 10, 10, 11), unit(false, () -> {
            final PluginCalls.Scope scope = PluginCalls.begin("外掛", false);
            final int before = PluginTick.get();
            nextTick(11);
            final int after = PluginTick.get();
            final int nested = event();
            PluginCalls.exit(scope);
            return List.of(before, after, nested, event());
        }));
    }

    @Test
    void staysTheSameUntilAKeptTokenIsReturned() throws Exception {
        assertEquals(List.of(10, 10, 11), unit(false, () -> {
            ActionHold.beforeUnit(ActionHold.ANY);
            final int first = event();
            nextTick(11);
            final int second = event();
            RegionAccess.safepoint();
            return List.of(first, second, event());
        }));
    }

    @Test
    void doesNotReuseTheTickOfAnEarlierHold() throws Exception {
        assertEquals(List.of(10, 11), unit(false, () -> {
            final int first = event();
            RegionAccess.safepoint();
            nextTick(11);
            ActionHold.beforeUnit(ActionHold.ANY);
            return List.of(first, event());
        }));
    }

    @Test
    void advancesTogetherWithTheSynchronousTasks() throws Exception {
        PluginTick.start(11);
        assertEquals(10, unit(false, PluginTickTest::event), "同步工作還沒開始");
        assertEquals(11, unit(true, PluginTickTest::event), "同步工作");
        assertEquals(11, unit(false, PluginTickTest::event), "同步工作執行過之後");
    }

    @Test
    void advancesWithoutAnySynchronousTask() throws Exception {
        nextTick(11);
        assertEquals(11, unit(false, PluginTickTest::event));
        assertEquals(11, PluginTick.get(), "不在外掛程式碼內，例如非同步執行緒");
    }
}
