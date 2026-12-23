package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import lightcone.plugin.GateConfig;
import lightcone.plugin.PluginGate;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 原版規則、觸發器、指令與外掛從不同區域同時更新同一份分數。取得獨占的時機和核心相同。 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ScoreboardConcurrencyTest {

    private static final int TIMES = 3000;
    private static final ScoreHolder HOLDER = ScoreHolder.forNameOnly("玩家");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 同時更新同一份分數不會遺失() throws Exception {
        final PluginGate<Object> gate = new PluginGate<>(GateConfig.DEFAULT, text -> {});
        final Scoreboard board = new Scoreboard();
        final Objective deaths = board.addObjective("deaths", ObjectiveCriteria.DEATH_COUNT, Component.literal("死亡次數"),
            ObjectiveCriteria.RenderType.INTEGER, false, null);
        final ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
        final Runnable rule = () -> board.forAllObjectives(ObjectiveCriteria.DEATH_COUNT, HOLDER, ScoreAccess::increment);
        final Runnable trigger = () -> {
            synchronized (board) {
                board.getOrCreatePlayerScore(HOLDER, deaths, true).add(1);
            }
        };
        final Runnable update = () -> {
            // 讀取與寫回是分開的兩次呼叫，中間沒有上鎖
            final int value = board.getOrCreatePlayerScore(HOLDER, deaths, true).get();
            Thread.onSpinWait();
            board.getOrCreatePlayerScore(HOLDER, deaths, true).set(value + 1);
        };
        final Runnable command = () -> {
            gate.enterExclusive("指令");
            gate.touchGlobal();
            update.run();
            gate.exitExclusive();
        };
        final Runnable plugin = () -> {
            gate.enter("外掛");
            gate.touchGlobal();
            update.run();
            gate.exit();
        };
        final Runnable readers = () -> {
            board.listPlayerScores(deaths);
            board.getObjectives().size();
        };
        final List<Runnable> work = List.of(rule, rule, trigger, command, plugin, readers);
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < work.size(); ++i) {
            final int region = i;
            final Thread thread = new Thread(() -> {
                try {
                    for (int n = 0; n < TIMES; ++n) {
                        gate.beginRegion(region);
                        work.get(region).run();
                        gate.endRegion();
                    }
                } catch (final Throwable ex) {
                    errors.add(ex);
                }
            }, "區域 " + i);
            thread.start();
            threads.add(thread);
        }
        for (final Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(100));
            assertTrue(!thread.isAlive(), gate::dump);
        }
        assertTrue(errors.isEmpty(), () -> errors.peek().toString());
        assertEquals(5 * TIMES, board.getOrCreatePlayerScore(HOLDER, deaths, true).get());
    }
}
