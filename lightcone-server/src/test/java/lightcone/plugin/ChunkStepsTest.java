package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChunkStepsTest {

    @BeforeEach
    void activate() throws Exception {
        active(true);
    }

    @AfterEach
    void deactivate() throws Exception {
        active(false);
    }

    private static void active(final boolean value) throws Exception {
        final var field = PluginTiers.class.getDeclaredField("active");
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    /** 卸下區塊途中不可以執行外掛要收的通知，整批做完才依序執行。 */
    @Test
    void leavingNotificationsWaitForTheWholeBatch() throws Exception {
        final List<String> order = new ArrayList<>();
        final FutureTask<Void> task = new FutureTask<>(() -> {
            assertFalse(ChunkSteps.notifyLater(() -> order.add("沒有在卸載")));
            ChunkSteps.beginUnload();
            assertTrue(ChunkSteps.notifyLater(() -> {
                order.add("甲");
                assertFalse(ChunkSteps.notifyLater(() -> order.add("通知途中")), "已經做完，之後離開的當場通知");
            }));
            assertTrue(ChunkSteps.notifyLater(() -> order.add("乙")));
            order.add("卸完");
            ChunkSteps.endUnload();
            assertFalse(ChunkSteps.notifyLater(() -> order.add("沒有在卸載")));
            ChunkSteps.beginUnload();
            ChunkSteps.endUnload();
            return null;
        });
        new TickThread(task, "ChunkStepsTest").start();
        task.get(20L, TimeUnit.SECONDS);
        assertEquals(List.of("卸完", "甲", "乙"), order);
    }

    @Test
    void nothingIsDeferredWithoutTheCoordinatorOrOnOtherThreads() throws Exception {
        assertFalse(ChunkSteps.notifyLater(() -> {}));
        active(false);
        final FutureTask<Void> task = new FutureTask<>(() -> {
            ChunkSteps.beginUnload();
            assertFalse(ChunkSteps.notifyLater(() -> {}), "沒有協調器時和 Folia 相同，當場通知");
            ChunkSteps.endUnload();
            return null;
        });
        new TickThread(task, "ChunkStepsTest").start();
        task.get(20L, TimeUnit.SECONDS);
    }
}
