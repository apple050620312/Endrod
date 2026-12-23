package lightcone.advancement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** 共用的條件清單，走訪順序必須和「每位玩家各自依序放進 HashMap」完全相同。 */
class TriggerGroupTest {

    private record Key(int id, int hash) {
        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    private static List<Map.Entry<Key, String>> entries(final Random random, final int count, final int hashes) {
        final List<Map.Entry<Key, String>> ret = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            ret.add(Map.entry(new Key(i, hashes == 0 ? random.nextInt() : random.nextInt(hashes) * 64), "v" + i));
        }
        return ret;
    }

    private static Map<Key, String> expected(final List<Map.Entry<Key, String>> entries, final boolean[] excluded) {
        final Map<Key, String> ret = new HashMap<>();
        for (int i = 0; i < excluded.length; ++i) {
            if (!excluded[i]) {
                ret.put(entries.get(i).getKey(), entries.get(i).getValue());
            }
        }
        return ret;
    }

    private static void assertSame(final Map<Key, String> expected, final Map<Key, String> actual) {
        assertEquals(new ArrayList<>(expected.entrySet()), new ArrayList<>(actual.entrySet()));
        assertEquals(expected.size(), actual.size());
        assertEquals(expected.isEmpty(), actual.isEmpty());
    }

    private static int check(final long seed, final int maxCount, final int hashes) {
        final Random random = new Random(seed);
        final List<Map.Entry<Key, String>> entries = entries(random, 1 + random.nextInt(maxCount), hashes);
        final TriggerGroup<Key, String> group = new TriggerGroup<>(entries);
        final boolean[] excluded = new boolean[entries.size()];
        assertSame(expected(entries, excluded), group.all());
        final double ratio = random.nextDouble();
        for (int i = 0; i < excluded.length; ++i) {
            excluded[i] = random.nextDouble() < ratio;
        }
        final Map<Key, String> expected = expected(entries, excluded);
        Map<Key, String> actual = group.without(excluded);
        assertSame(expected, actual);
        final int regular = actual instanceof ListenerView ? 1 : 0;
        // 授予會移除條件，撤銷會加回去
        for (int step = 0; step < 60; ++step) {
            final Map.Entry<Key, String> entry = entries.get(random.nextInt(entries.size()));
            assertEquals(expected.containsKey(entry.getKey()), actual.containsKey(entry.getKey()));
            assertEquals(expected.get(entry.getKey()), actual.get(entry.getKey()));
            if (random.nextInt(4) != 0) {
                expected.remove(entry.getKey());
                if (actual instanceof ListenerView<Key, String> view) {
                    view.deactivate(entry.getKey());
                } else if (!actual.isEmpty()) {
                    actual.remove(entry.getKey());
                }
            } else if (step > 30 && !expected.isEmpty()) {
                if (actual instanceof ListenerView<Key, String> view) {
                    actual = view.toHashMap();
                }
                expected.put(entry.getKey(), entry.getValue());
                actual.put(entry.getKey(), entry.getValue());
            }
            assertSame(expected, actual);
        }
        return regular;
    }

    @Test
    void sameOrderAsHashMap() {
        int regular = 0;
        for (int seed = 0; seed < 3000; ++seed) {
            regular += check(seed, seed % 10 == 0 ? 2000 : 60, 0);
        }
        assertTrue(regular > 2900, "幾乎都要用得到共用的清單，實際 " + regular);
    }

    @Test
    void sameOrderWhenManyKeysCollide() {
        int regular = 0;
        for (int seed = 0; seed < 3000; ++seed) {
            regular += check(seed, 200, 1 + seed % 40);
        }
        assertTrue(regular > 0 && regular < 3000, "兩種做法都要測到，實際 " + regular);
    }

    @Test
    void copyDoesNotChangeTheSharedMap() {
        final List<Map.Entry<Key, String>> entries = entries(new Random(1), 100, 0);
        final TriggerGroup<Key, String> group = new TriggerGroup<>(entries);
        final Map<Key, String> copy = group.copyOfAll();
        assertTrue(((ListenerView<Key, String>)copy).deactivate(entries.get(5).getKey()));
        assertFalse(((ListenerView<Key, String>)copy).deactivate(entries.get(5).getKey()));
        assertFalse(copy.containsKey(entries.get(5).getKey()));
        assertEquals(100, group.all().size());
        assertTrue(group.all().containsKey(entries.get(5).getKey()));
    }

    /** 不同區域的玩家同時登入與取得進度，各自的清單不可以互相影響，共用的那一份也不可以改變。 */
    @Test
    void concurrentPlayersDoNotAffectEachOther() throws Exception {
        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 200; ++round) {
                // 後半會有很多碰撞，讓改用一般 HashMap 的情況也測到
                final List<Map.Entry<Key, String>> entries = entries(new Random(round), 300, round < 100 ? 0 : 20);
                final TriggerGroup<Key, String> group = new TriggerGroup<>(entries);
                final CyclicBarrier start = new CyclicBarrier(threads);
                final List<Future<?>> players = new ArrayList<>();
                for (int thread = 0; thread < threads; ++thread) {
                    final Random random = new Random(round * 100L + thread);
                    players.add(pool.submit(() -> {
                        start.await(30, TimeUnit.SECONDS);
                        for (int login = 0; login < 5; ++login) {
                            login(group, entries, random, login == 0);
                        }
                        return null;
                    }));
                }
                for (final Future<?> player : players) {
                    player.get(60, TimeUnit.SECONDS);
                }
                assertSame(expected(entries, new boolean[entries.size()]), group.all());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static void login(final TriggerGroup<Key, String> group, final List<Map.Entry<Key, String>> entries, final Random random, final boolean fresh) {
        final boolean[] excluded = new boolean[entries.size()];
        for (int i = 0; i < excluded.length && !fresh; ++i) {
            excluded[i] = random.nextInt(3) == 0;
        }
        final Map<Key, String> expected = expected(entries, excluded);
        final Map<Key, String> actual = fresh ? group.copyOfAll() : group.without(excluded);
        for (int step = 0; step < 100; ++step) {
            final Key key = entries.get(random.nextInt(entries.size())).getKey();
            expected.remove(key);
            if (actual instanceof ListenerView<Key, String> view) {
                view.deactivate(key);
            } else {
                actual.remove(key);
            }
        }
        assertSame(expected, actual);
    }
}
