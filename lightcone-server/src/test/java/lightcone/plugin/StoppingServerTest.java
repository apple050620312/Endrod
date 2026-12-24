package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoppingServerTest {

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void canBeTurnedOff() throws Exception {
        LightConeConfig.load(this.dir.resolve("new.yml"));
        assertTrue(LightConeConfig.get().plugins.stoppingAccess());
        LightConeConfig.load(Files.writeString(this.dir.resolve("off.yml"), "plugins:\n  stopping-access: false\n"));
        assertFalse(LightConeConfig.get().plugins.stoppingAccess());
    }

    /** 只有關閉伺服器的執行緒可以；區域執行緒與外掛自己的執行緒照原本的方式判斷。 */
    @Test
    void otherThreadsAreNotAffected() throws Exception {
        assertFalse(StoppingServer.ownsEverything());
        final AtomicReference<Boolean> answer = new AtomicReference<>();
        final Thread region = new TickThread(() -> answer.set(StoppingServer.ownsEverything()), "區域執行緒");
        region.start();
        region.join();
        assertEquals(false, answer.get());
    }

    @Test
    void finishesTheTaskBeforeReturning() {
        final AtomicReference<ScheduledTask.ExecutionState> during = new AtomicReference<>();
        final ScheduledTask task = StoppingServer.perform(plugin(new ArrayList<>()), self -> during.set(self.getExecutionState()));
        assertEquals(ScheduledTask.ExecutionState.RUNNING, during.get());
        assertEquals(ScheduledTask.ExecutionState.FINISHED, task.getExecutionState());
        assertEquals(ScheduledTask.CancelledState.ALREADY_EXECUTED, task.cancel());
    }

    /** 一個工作失敗不可以讓外掛停用到一半就結束。 */
    @Test
    void reportsFailuresInsteadOfThrowing() {
        final List<String> logged = new ArrayList<>();
        assertNotNull(StoppingServer.perform(plugin(logged), _ -> {
            throw new IllegalStateException("測試");
        }));
        assertEquals(1, logged.size());
        assertNotNull(StoppingServer.perform(plugin(logged), _ -> {}));
    }

    /** 每次都重新排自己的工作不會停不下來。 */
    @Test
    void refusesEndlessTasks() {
        final Plugin plugin = plugin(new ArrayList<>());
        final int[] runs = {0};
        final Consumer<ScheduledTask>[] again = new Consumer[1];
        again[0] = _ -> {
            ++runs[0];
            StoppingServer.perform(plugin, again[0]);
        };
        again[0].accept(null);
        assertEquals(17, runs[0]);
        assertNotNull(StoppingServer.perform(plugin, _ -> {}));
    }

    private static Plugin plugin(final List<String> logged) {
        final Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setFilter(line -> logged.add(line.getMessage()));
        final PluginMeta meta = proxy(PluginMeta.class, name -> "測試外掛");
        return proxy(Plugin.class, name -> name.equals("getLogger") ? logger : name.equals("getPluginMeta") ? meta : null);
    }

    private static <T> T proxy(final Class<T> type, final Function<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (_, method, _) -> answers.apply(method.getName())));
    }
}
