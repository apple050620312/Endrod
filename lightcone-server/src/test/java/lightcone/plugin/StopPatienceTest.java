package lightcone.plugin;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StopPatienceTest {

    private static final Map<String, String> LOADERS = Map.of("Example-1.0.jar", "Example");

    private static StackTraceElement frame(final String loader, final String type) {
        return new StackTraceElement(loader, null, null, type, "method", null, 1);
    }

    private static String waiting(final StackTraceElement... stack) {
        return StopPatience.waitingPlugin(stack, LOADERS);
    }

    @Test
    void 分辨是誰在等() {
        final StackTraceElement park = frame(null, "jdk.internal.misc.Unsafe");
        final StackTraceElement future = frame(null, "java.util.concurrent.CompletableFuture");
        final StackTraceElement plugin = frame("Example-1.0.jar", "example.Listener");
        final StackTraceElement core = frame("app", "io.papermc.paper.threadedregions.TickRegionScheduler");
        assertEquals("Example", waiting(park, future, plugin, core));
        assertEquals("Example", waiting(park, frame("app", "com.google.common.util.concurrent.Futures"), plugin, core));
        assertEquals("Example", waiting(frame(null, "java.lang.Object"), frame("app", "org.bukkit.craftbukkit.scheduler.CraftFuture"), plugin, core));
        assertNull(waiting(park, frame("app", "net.minecraft.server.level.ServerChunkCache"), plugin, core), "載入區塊會自己做完");
        assertNull(waiting(park, future, core));
    }

    private static List<PluginGate.Running<Object>> running(final Thread... threads) {
        return java.util.Arrays.stream(threads).map(thread -> new PluginGate.Running<>(thread, (Object)null)).toList();
    }

    @Test
    void 全部都在外掛裡等才提早放棄() {
        final Thread stuck = new Thread("stuck");
        final Thread busy = new Thread("busy");
        final StopPatience patience = new StopPatience(thread -> thread == stuck ? "Example" : null);
        final long second = TimeUnit.SECONDS.toNanos(1L);
        assertFalse(patience.isOver(second - 1L, running(stuck)));
        assertFalse(patience.isOver(second, running(stuck, busy)), "還有在執行的");
        assertFalse(patience.isOver(second * 2L, running()), "大家都停在協調器裡，輪到時會往前走");
        assertFalse(patience.isOver(second * 3L, running(stuck)), "可能馬上就等到了");
        assertFalse(patience.isOver(second * 3L + 1L, running(stuck)), "太快再看一次沒有意義");
        assertTrue(patience.isOver(second * 4L, running(stuck)));
        final RuntimeException failure = patience.failure("caller");
        assertInstanceOf(IllegalStateException.class, failure);
        assertTrue(failure.getMessage().contains("外掛 Example"), failure::getMessage);
    }

    @Test
    void 一直很忙也有上限() {
        final Thread busy = new Thread("busy");
        final StopPatience patience = new StopPatience(thread -> null);
        assertFalse(patience.isOver(StopPatience.LIMIT_NANOS - 1L, running(busy)));
        assertInstanceOf(CrossRegionConflictException.class, patience.failure("caller"), "沒有放棄卻沒取得，只會是關閉伺服器");
        assertTrue(patience.isOver(StopPatience.LIMIT_NANOS + TimeUnit.SECONDS.toNanos(1L), running(busy)));
        assertInstanceOf(StuckRegionsException.class, patience.failure("caller"));
    }
}
