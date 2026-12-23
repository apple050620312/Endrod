package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SectionTasksTest {

    private final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<String>>> from = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<String>>> into = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap fromHolds = new Long2IntOpenHashMap();
    private final Long2IntOpenHashMap holds = new Long2IntOpenHashMap();

    private static void add(final Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<String>>> map, final long section, final long tick, final String task) {
        map.computeIfAbsent(section, k -> new Long2ObjectOpenHashMap<>()).computeIfAbsent(tick, k -> new ArrayList<>()).add(task);
    }

    @Test
    void 同一個_section_兩邊都有排程時全部保留() {
        add(this.into, 1L, 105L, "a");
        add(this.into, 1L, 200L, "b");
        add(this.from, 1L, 5L, "c");
        add(this.from, 1L, 7L, "d");
        SectionTasks.merge(this.from, this.into, 100L, this.fromHolds, this.holds);

        assertEquals(List.of("a", "c"), this.into.get(1L).get(105L));
        assertEquals(List.of("d"), this.into.get(1L).get(107L));
        assertEquals(List.of("b"), this.into.get(1L).get(200L));
        assertEquals(1, this.holds.get(1L));
    }

    @Test
    void 只有一邊有排程時不會多出參照() {
        add(this.into, 1L, 105L, "a");
        add(this.from, 2L, 5L, "c");
        SectionTasks.merge(this.from, this.into, 100L, this.fromHolds, this.holds);
        assertEquals(List.of("c"), this.into.get(2L).get(105L));
        assertEquals(0, this.holds.get(1L) + this.holds.get(2L));
    }

    @Test
    void 隨機合併後排程與參照的總數不變() {
        final Random random = new Random(1);
        for (int round = 0; round < 500; ++round) {
            final List<Long2ObjectOpenHashMap<Long2ObjectOpenHashMap<List<String>>>> maps = new ArrayList<>();
            final List<Long2IntOpenHashMap> extra = new ArrayList<>();
            final TreeMap<String, Long> expected = new TreeMap<>();
            int references = 0;
            final int count = 2 + random.nextInt(4);
            for (int i = 0; i < count; ++i) {
                maps.add(new Long2ObjectOpenHashMap<>());
                extra.add(new Long2IntOpenHashMap());
                for (int k = random.nextInt(12); k > 0; --k) {
                    final long tick = random.nextInt(6);
                    final String name = i + ":" + k;
                    add(maps.get(i), random.nextInt(4), tick, name);
                    expected.put(name, tick);
                }
                references += maps.get(i).size();
            }
            while (maps.size() > 1) {
                final int offset = random.nextInt(5);
                final var source = maps.remove(maps.size() - 1);
                final Long2IntOpenHashMap sourceExtra = extra.remove(extra.size() - 1);
                source.values().forEach(s -> s.forEach((tick, tasks) -> tasks.forEach(t -> expected.put(t, tick + offset))));
                final int target = random.nextInt(maps.size());
                SectionTasks.merge(source, maps.get(target), offset, sourceExtra, extra.get(target));
            }
            final TreeMap<String, Long> actual = new TreeMap<>();
            maps.get(0).values().forEach(s -> s.forEach((tick, tasks) -> tasks.forEach(t -> actual.put(t, tick))));
            assertEquals(expected, actual);
            assertEquals(references, maps.get(0).size() + extra.get(0).values().intStream().sum());
        }
    }
}
