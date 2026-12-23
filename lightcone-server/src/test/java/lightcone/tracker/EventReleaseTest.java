package lightcone.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Server;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

/** 追蹤途中觸發的事件不論有沒有列舉在 TrackerPass#update，監聽者執行前都要停止使用篩選結果。 */
@Timeout(30)
class EventReleaseTest {

    /** 沒有列舉在 TrackerPass#update 的事件。 */
    public static final class UnlistedEvent extends Event {
        static final HandlerList HANDLERS = new HandlerList();

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    private static <T> T stub(final Class<T> type) {
        return type.cast(Proxy.newProxyInstance(EventReleaseTest.class.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) ->
            switch (method.getName()) {
                case "isPrimaryThread", "isEnabled" -> true;
                case "hashCode" -> 1;
                case "equals" -> proxy == args[0];
                default -> method.getReturnType() == boolean.class ? false : null;
            }));
    }

    private static Field field(final Class<?> owner, final String name) throws ReflectiveOperationException {
        final Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @AfterEach
    void clear() {
        HandlerList.unregisterAll();
    }

    /** @return 監聽者執行時，篩選結果是否仍在使用；沒有監聽者時是事件結束後的狀態 */
    private static List<Boolean> fire(final boolean withListener) throws Exception {
        final Unsafe unsafe = (Unsafe)field(Unsafe.class, "theUnsafe").get(null);
        final TrackerPass pass = new TrackerPass("測試");
        final RegionizedWorldData worldData = (RegionizedWorldData)unsafe.allocateInstance(RegionizedWorldData.class);
        unsafe.putObject(worldData, unsafe.objectFieldOffset(RegionizedWorldData.class.getDeclaredField("lightcone$tracker")), pass);
        final Field filtered = field(TrackerPass.class, "filtered");
        filtered.setBoolean(pass, true);

        final List<Boolean> seen = new ArrayList<>();
        if (withListener) {
            UnlistedEvent.HANDLERS.register(new RegisteredListener(new Listener() {}, (listener, event) -> seen.add(pass.isFiltered()), EventPriority.NORMAL, stub(Plugin.class), false));
        }
        final Class<?> managerClass = Class.forName("io.papermc.paper.plugin.manager.PaperEventManager");
        final Constructor<?> manager = managerClass.getDeclaredConstructor(Server.class);
        manager.setAccessible(true);
        final Object events = manager.newInstance(stub(Server.class));
        final var callEvent = managerClass.getDeclaredMethod("callEvent", Event.class);
        callEvent.setAccessible(true);

        final Class<?> runner = Class.forName(TickRegionScheduler.class.getName() + "$TickThreadRunner");
        final Constructor<?> newRunner = runner.getDeclaredConstructor(ThreadGroup.class, Runnable.class, String.class);
        newRunner.setAccessible(true);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread = (Thread)newRunner.newInstance(Thread.currentThread().getThreadGroup(), (Runnable)() -> {
            try {
                field(runner, "currentTickingWorldRegionizedData").set(Thread.currentThread(), worldData);
                callEvent.invoke(events, new UnlistedEvent());
                if (!withListener) {
                    seen.add(pass.isFiltered());
                }
            } catch (final Throwable t) {
                failure.set(t);
            }
        }, "測試區域");
        thread.start();
        thread.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        return seen;
    }

    @Test
    void 監聽者執行前就停止使用篩選結果() throws Exception {
        assertEquals(List.of(false), fire(true));
    }

    @Test
    void 沒有監聽者時繼續使用篩選結果() throws Exception {
        assertTrue(fire(false).getFirst());
    }
}
