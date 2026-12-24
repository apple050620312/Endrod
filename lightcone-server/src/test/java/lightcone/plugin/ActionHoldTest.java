package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 動作先取得權杖，以及等待之後核心能不能繼續存取被搬走的對象。 */
class ActionHoldTest {

    private interface Body {
        void run() throws Exception;
    }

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

    private static FutureTask<Void> start(final Body body) {
        final FutureTask<Void> task = new FutureTask<>(() -> {
            body.run();
            return null;
        });
        new TickThread(task, "ActionHoldTest").start();
        return task;
    }

    /** 另一條執行緒在 {@code region} 執行外掛時，這裡執行 {@code waiting}；{@code foreign} 不是 null 時外掛會存取它。 */
    private static void against(final Object region, final Object foreign, final Body waiting) throws Exception {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch arrived = new CountDownLatch(1);
        final FutureTask<Void> other = start(() -> {
            RegionAccess.beginRegion(null, region);
            PluginCalls.GATE.enter("別的外掛");
            entered.countDown();
            arrived.await(10L, TimeUnit.SECONDS);
            TimeUnit.MILLISECONDS.sleep(100L); // 讓對方真的開始等
            if (foreign != null) {
                PluginCalls.GATE.touchForeign(foreign);
            }
            PluginCalls.GATE.exit();
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
        final FutureTask<Void> mine = start(() -> {
            entered.await(10L, TimeUnit.SECONDS);
            arrived.countDown();
            waiting.run();
        });
        mine.get(20L, TimeUnit.SECONDS);
        other.get(20L, TimeUnit.SECONDS);
    }

    @Test
    void doesNothingWithoutQueuedPlugins() throws Exception {
        active(false);
        start(() -> {
            assertFalse(ActionHold.beforeUnit(ActionHold.ANY));
            assertFalse(ActionHold.beforeAction(ActionHold.ANY));
            assertFalse(ActionHold.waitedSince(ActionHold.mark()));
        }).get(10L, TimeUnit.SECONDS);
    }

    /** 只有原版指令使用協調器時，一般伺服器不可以多讀方塊；資料包會執行函式時，操作途中可能等待，就要記下來比對。 */
    @Test
    void isActiveOnlyWhenAnActionCanWait() throws Exception {
        final var commands = PluginTiers.class.getDeclaredField("commandsOnly");
        final var triggers = lightcone.command.Functions.class.getDeclaredField("triggers");
        commands.setAccessible(true);
        triggers.setAccessible(true);
        commands.setBoolean(null, true);
        try {
            start(() -> assertFalse(ActionHold.isActive())).get(10L, TimeUnit.SECONDS);
            triggers.setBoolean(null, true);
            start(() -> assertTrue(ActionHold.isActive())).get(10L, TimeUnit.SECONDS);
            triggers.setBoolean(null, false);
            commands.setBoolean(null, false);
            start(() -> assertTrue(ActionHold.isActive())).get(10L, TimeUnit.SECONDS);
        } finally {
            triggers.setBoolean(null, false);
            commands.setBoolean(null, false);
        }
    }

    @Test
    void ignoresEventsNobodyListensTo() throws Exception {
        start(() -> {
            RegionAccess.beginRegion(null, new Object());
            assertFalse(ActionHold.beforeAction(ActionHold.events(new HandlerList())));
            RegionAccess.endRegion();
        }).get(10L, TimeUnit.SECONDS);
        assertFalse(ActionHold.beforeAction(ActionHold.ANY), "不是 tick 執行緒");
    }

    @Test
    void waitsOnceAndKeepsUntilTheUnitEnds() throws Exception {
        final Object region = new Object();
        against(new Object(), null, () -> {
            RegionAccess.beginRegion(null, region);
            final int mark = ActionHold.mark();
            assertTrue(ActionHold.beforeAction(ActionHold.ANY));
            assertTrue(ActionHold.waitedSince(mark));
            assertFalse(ActionHold.beforeAction(ActionHold.ANY), "已經持有");
            final int held = ActionHold.mark();
            assertFalse(PluginCalls.waited(PluginContext.current(), PluginCalls.GATE.enter("外掛")), "保留期間觸發事件不再等待");
            PluginCalls.GATE.exit();
            assertEquals(held, ActionHold.mark());
            assertFalse(PluginContext.current().retained, "沒有人碰過這個區域");
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
    }

    /** 一個工作單位連續做很多步時，每一步做完就歸還，別的區域不必等全部做完。 */
    @Test
    void stepReturnsTheTokenWhenItIsDone() throws Exception {
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch passed = new CountDownLatch(1);
        final FutureTask<Void> mine = start(() -> {
            RegionAccess.beginRegion(null, "甲");
            assertTrue(ActionHold.beforeStep(ActionHold.ANY), "這次才取得");
            assertFalse(ActionHold.beforeStep(ActionHold.ANY), "裡面的步驟沿用，不可以由它歸還");
            assertTrue(PluginCalls.GATE.hasToken());
            held.countDown();
            TimeUnit.MILLISECONDS.sleep(100L); // 讓對方真的開始等
            assertEquals(1L, passed.getCount(), "這一步還沒做完");
            ActionHold.afterStep();
            assertFalse(PluginCalls.GATE.hasToken());
            assertTrue(passed.await(10L, TimeUnit.SECONDS), "工作單位還沒結束，別的區域就可以執行外掛");
            RegionAccess.endRegion();
        });
        final FutureTask<Void> other = start(() -> {
            assertTrue(held.await(10L, TimeUnit.SECONDS));
            RegionAccess.beginRegion(null, "乙");
            PluginCalls.GATE.enter("別的外掛");
            passed.countDown();
            PluginCalls.GATE.exit();
            RegionAccess.endRegion();
        });
        mine.get(20L, TimeUnit.SECONDS);
        other.get(20L, TimeUnit.SECONDS);
    }

    /** 操作已經留著權杖，途中做的步驟不可以把它還掉。 */
    @Test
    void stepInsideAnActionKeepsItsToken() throws Exception {
        start(() -> {
            RegionAccess.beginRegion(null, "甲");
            ActionHold.beforeAction(ActionHold.ANY);
            assertFalse(ActionHold.beforeStep(ActionHold.ANY));
            assertTrue(PluginCalls.GATE.hasToken());
            RegionAccess.safepoint();
            assertFalse(PluginCalls.GATE.hasToken());
            assertFalse(ActionHold.beforeStep(ActionHold.events(new HandlerList())), "沒有人監聽");
            assertFalse(PluginCalls.GATE.hasToken());
            PluginCalls.GATE.enter("外掛");
            assertFalse(ActionHold.beforeStep(ActionHold.ANY), "外掛裡面本來就持有");
            PluginCalls.GATE.exit();
            RegionAccess.endRegion();
        }).get(10L, TimeUnit.SECONDS);
        active(false);
        start(() -> assertFalse(ActionHold.beforeStep(ActionHold.ANY))).get(10L, TimeUnit.SECONDS);
    }

    /** 操作結束時還有別的外掛在等：觸發的函式要在歸還權杖之前執行，中間不可以插進別人。 */
    @Test
    void runsDeferredFunctionsBeforeReleasingTheToken() throws Exception {
        final var field = lightcone.command.Functions.class.getDeclaredField("DEFERRED");
        field.setAccessible(true);
        final var deferred = (lightcone.command.DeferredRuns)field.get(null);
        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch held = new CountDownLatch(1);
        final FutureTask<Void> mine = start(() -> {
            RegionAccess.beginRegion(null, "玩家的區域");
            ActionHold.beforeUnit(ActionHold.ANY);
            held.countDown();
            TimeUnit.MILLISECONDS.sleep(100L); // 讓對方真的開始等
            deferred.add(() -> order.add(PluginCalls.GATE.isExclusive() ? "函式" : "沒有獨占"));
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
        final FutureTask<Void> other = start(() -> {
            assertTrue(held.await(10L, TimeUnit.SECONDS));
            RegionAccess.beginRegion(null, "外掛的區域");
            PluginCalls.GATE.enter("別的外掛");
            order.add("別的外掛");
            PluginCalls.GATE.exit();
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
        mine.get(20L, TimeUnit.SECONDS);
        other.get(20L, TimeUnit.SECONDS);
        assertEquals(List.of("函式", "別的外掛"), order);
    }

    /** 最後一個安全點之後才留下的函式，要交給全域區域；留在執行緒上的話，關閉伺服器時會漏掉。 */
    @Test
    void passesOnWhatIsLeftWhenTheRegionEnds() throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap(); // 交給全域區域時會用到區塊票的登錄表
        final var field = lightcone.command.Functions.class.getDeclaredField("DEFERRED");
        field.setAccessible(true);
        final var deferred = (lightcone.command.DeferredRuns)field.get(null);
        final var scheduler = io.papermc.paper.threadedregions.TickRegions.class.getDeclaredField("scheduler");
        scheduler.setAccessible(true);
        scheduler.set(null, new TickRegionScheduler(TickRegionScheduler.SchedulerType.EDF, 1)); // 沒有啟動，所以要由關閉伺服器的步驟做完
        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        try {
            start(() -> {
                RegionAccess.beginRegion(null, new Object());
                deferred.add(() -> order.add("函式"));
                RegionAccess.endRegion();
                assertFalse(deferred.isPending());
            }).get(10L, TimeUnit.SECONDS);
            assertEquals(List.of(), order);
            start(lightcone.command.Functions::finishLater).get(10L, TimeUnit.SECONDS);
            assertEquals(List.of("函式"), order);
        } finally {
            scheduler.set(null, null);
            lightcone.schedule.RegionHelpers.shutdown();
        }
    }

    /** 核心先取得權杖時，這條執行緒可能還沒執行過任何外掛；診斷不可以丟出例外，否則區域會停止。 */
    @Test
    void reportsOvertakingWithoutAnyPlugin() {
        PluginCalls.reportOvertaken(null);
    }

    @Test
    void followsObjectsMovedWhileWaiting() throws Exception {
        final Object region = new Object();
        against(new Object(), region, () -> {
            RegionAccess.beginRegion(null, region);
            assertTrue(ActionHold.beforeAction(ActionHold.ANY));
            assertTrue(PluginContext.current().retained, "區域被碰過，之後要能存取被搬走的對象");
            assertTrue(PluginCalls.GATE.isExclusive());
            RegionAccess.safepoint();
            assertFalse(PluginContext.current().retained, "單位結束要歸還");
            assertFalse(PluginCalls.GATE.isExclusive());
            RegionAccess.endRegion();
        });
    }

    @Test
    void eventsAlsoFollowMovedObjects() throws Exception {
        final Object region = new Object();
        against(new Object(), region, () -> {
            RegionAccess.beginRegion(null, region);
            assertTrue(PluginCalls.waited(PluginContext.current(), PluginCalls.GATE.enter("外掛")));
            PluginCalls.GATE.exit();
            assertTrue(PluginContext.current().retained, "事件結束後核心還要存取被搬走的對象");
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
    }

    @Test
    void neverWaitsWhileHoldingAreaLocks() throws Exception {
        final Object region = new Object();
        against(new Object(), null, () -> {
            RegionAccess.beginRegion(null, region);
            final PluginContext context = PluginContext.current();
            context.areaLocks = 1;
            final long start = System.nanoTime();
            assertFalse(ActionHold.beforeAction(ActionHold.ANY));
            assertFalse(ActionHold.beforeUnit(ActionHold.ANY));
            assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(80L), "不可以等待");
            context.areaLocks = 0;
            RegionAccess.endRegion();
        });
    }

    /** 外掛讀過別的區域之後卡在對方手上的鎖，對方先前進過；下次存取別的區域時，核心一定要知道。 */
    @Test
    void remembersThatOthersAdvancedWhileStuckOnALock() throws Exception {
        final ReentrantLock wanted = new ReentrantLock();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch locked = new CountDownLatch(1);
        final FutureTask<Void> other = start(() -> {
            RegionAccess.beginRegion(null, new Object());
            entered.await(10L, TimeUnit.SECONDS);
            wanted.lock();
            locked.countDown();
            PluginCalls.GATE.enter("乙");
            PluginCalls.GATE.exit();
            wanted.unlock();
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        });
        start(() -> {
            RegionAccess.beginRegion(null, new Object());
            final PluginContext context = PluginContext.current();
            final PluginCalls.Scope call = PluginCalls.begin("甲", false);
            assertEquals("甲", context.plugin);
            entered.countDown();
            locked.await(10L, TimeUnit.SECONDS);
            TimeUnit.MILLISECONDS.sleep(100L); // 讓對方真的開始等
            final Object foreign = new Object();
            final int mark = ActionHold.mark();
            RegionAccess.touch(context, foreign);
            assertFalse(ActionHold.waitedSince(mark), "還沒有別人前進過");
            wanted.lock();
            wanted.unlock();
            RegionAccess.touch(context, foreign);
            assertTrue(ActionHold.waitedSince(mark), "先前讀到的狀態可能過期");
            final int told = ActionHold.mark();
            RegionAccess.touch(context, foreign);
            assertFalse(ActionHold.waitedSince(told), "同一次只算一次");
            PluginCalls.exit(call);
            RegionAccess.safepoint();
            RegionAccess.endRegion();
        }).get(20L, TimeUnit.SECONDS);
        other.get(20L, TimeUnit.SECONDS);
    }
}
