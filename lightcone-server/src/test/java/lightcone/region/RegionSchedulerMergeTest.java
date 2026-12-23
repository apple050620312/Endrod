package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.papermc.paper.threadedregions.RegionizedData;
import io.papermc.paper.threadedregions.TickRegions;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 直接呼叫伺服器使用的合併程式：同一個 section 兩邊都有排程時不可以遺失。 */
class RegionSchedulerMergeTest {

    private static final Class<?> SCHEDULER = type();

    private static Class<?> type() {
        try {
            return Class.forName("io.papermc.paper.threadedregions.scheduler.FoliaRegionScheduler$Scheduler");
        } catch (final ClassNotFoundException ex) {
            throw new AssertionError(ex);
        }
    }

    private static Object create() throws Exception {
        final Constructor<?> constructor = SCHEDULER.getDeclaredConstructor(TickRegions.TickRegionData.class);
        constructor.setAccessible(true);
        return constructor.newInstance((Object)null);
    }

    @SuppressWarnings("unchecked")
    private static Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<Object>>> tasks(final Object scheduler) throws Exception {
        final Field field = SCHEDULER.getDeclaredField("tasksByDeadlineBySection");
        field.setAccessible(true);
        return (Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<Object>>>)field.get(scheduler);
    }

    private static void add(final Object scheduler, final long section, final long tick, final Object task) throws Exception {
        tasks(scheduler).computeIfAbsent(section, k -> new Long2ObjectOpenHashMap<>()).computeIfAbsent(tick, k -> new ArrayList<>()).add(task);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 合併後兩邊的排程都在() throws Exception {
        final Field field = SCHEDULER.getDeclaredField("REGIONISER_CALLBACK");
        field.setAccessible(true);
        final RegionizedData.RegioniserCallback<Object> callback = (RegionizedData.RegioniserCallback<Object>)field.get(null);
        final Object into = create();
        final Object from = create();
        add(into, 7L, 30L, "a");
        add(from, 7L, 20L, "b");
        add(from, 7L, 25L, "c");
        add(from, 8L, 25L, "d");
        callback.merge(from, into, 10L);

        assertEquals(List.of("a", "b"), tasks(into).get(7L).get(30L));
        assertEquals(List.of("c"), tasks(into).get(7L).get(35L));
        assertEquals(List.of("d"), tasks(into).get(8L).get(35L));
    }
}
