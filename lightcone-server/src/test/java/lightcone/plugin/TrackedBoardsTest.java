package lightcone.plugin;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TrackedBoardsTest {

    private static final ScoreHolder HOLDER = () -> "holder";

    private static void objective(final Scoreboard board, final String name, final ObjectiveCriteria criteria) {
        board.addObjective(name, criteria, Component.empty(), ObjectiveCriteria.RenderType.INTEGER, true, null);
    }

    private static int visits(final TrackedBoards boards) {
        final AtomicInteger visits = new AtomicInteger();
        boards.forAllObjectives(ObjectiveCriteria.DEATH_COUNT, HOLDER, score -> visits.incrementAndGet());
        return visits.get();
    }

    @Test
    void 兩個區域同時登記同一個計分板只算一次() throws Exception {
        for (int round = 0; round < 500; round++) {
            final TrackedBoards boards = new TrackedBoards();
            final Scoreboard board = new Scoreboard();
            objective(board, "deaths", ObjectiveCriteria.DEATH_COUNT);
            final CyclicBarrier start = new CyclicBarrier(2);
            final Runnable add = () -> {
                try {
                    start.await();
                } catch (final Exception ex) {
                    throw new IllegalStateException(ex);
                }
                boards.add(board);
            };
            final Thread other = Thread.ofPlatform().start(add);
            add.run();
            other.join();
            assertEquals(1, visits(boards));
        }
    }

    @Test
    void 走訪時可以同時加入計分板() throws Exception {
        final TrackedBoards boards = new TrackedBoards();
        final Scoreboard first = new Scoreboard();
        objective(first, "deaths", ObjectiveCriteria.DEATH_COUNT);
        boards.add(first);
        final Scoreboard[] others = new Scoreboard[2000];
        final Thread adder = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < others.length; i++) {
                boards.add(others[i] = new Scoreboard());
            }
        });
        do {
            assertEquals(1, visits(boards));
        } while (adder.isAlive());
        adder.join();
        for (final Scoreboard board : others) {
            objective(board, "deaths", ObjectiveCriteria.DEATH_COUNT);
        }
        assertEquals(1 + others.length, visits(boards));
    }

    @Test
    void 新增其他目標時仍查得到已有的條件() throws Exception {
        final ObjectiveCriteria[] all = ObjectiveCriteria.getCustomCriteriaNames().stream()
            .map(name -> ObjectiveCriteria.byName(name).orElseThrow()).filter(criteria -> criteria != ObjectiveCriteria.DEATH_COUNT)
            .toArray(ObjectiveCriteria[]::new);
        final AtomicReference<Scoreboard> current = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicBoolean done = new AtomicBoolean();
        final Thread reader = Thread.ofPlatform().start(() -> {
            try {
                while (!done.get()) {
                    final Scoreboard board = current.get();
                    assertTrue(board == null || board.lightcone$tracks(ObjectiveCriteria.DEATH_COUNT), "查不到已有的條件");
                }
            } catch (final Throwable ex) {
                failure.set(ex);
            }
        });
        for (int round = 0; round < 20_000 && failure.get() == null; round++) {
            final Scoreboard board = new Scoreboard();
            objective(board, "deaths", ObjectiveCriteria.DEATH_COUNT);
            current.set(board);
            for (final ObjectiveCriteria criteria : all) {
                objective(board, criteria.getName(), criteria);
            }
        }
        done.set(true);
        reader.join();
        assertNull(failure.get(), () -> "錯誤：" + failure.get());
    }

    @Test
    void 最後一個目標移除後不再追蹤() {
        final Scoreboard board = new Scoreboard();
        objective(board, "a", ObjectiveCriteria.DEATH_COUNT);
        objective(board, "b", ObjectiveCriteria.DEATH_COUNT);
        board.removeObjective(board.getObjective("a"));
        assertTrue(board.lightcone$tracks(ObjectiveCriteria.DEATH_COUNT));
        board.removeObjective(board.getObjective("b"));
        assertFalse(board.lightcone$tracks(ObjectiveCriteria.DEATH_COUNT));
    }
}
