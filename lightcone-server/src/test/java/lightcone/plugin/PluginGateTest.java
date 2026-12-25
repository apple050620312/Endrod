package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PluginGateTest {

    private interface Body {
        void run() throws Exception;
    }

    private record Task(Thread thread, CompletableFuture<Void> done) {
        void join() throws Exception {
            // 只用來抓真的卡住。低優先權在忙碌的電腦上可能十幾秒都沒排到，不可以當成卡住
            done.get(60, TimeUnit.SECONDS);
        }
    }

    /** 預設照常執行，讓個別測試改其中一項。 */
    private static class Control implements ThreadControl {
        @Override
        public long nanoTime() {
            return SYSTEM.nanoTime();
        }

        @Override
        public boolean spin(BooleanSupplier awake, long nanos) {
            return SYSTEM.spin(awake, nanos);
        }

        @Override
        public void park(long nanos) {
            SYSTEM.park(nanos);
        }

        @Override
        public void unpark(Thread thread) {
            SYSTEM.unpark(thread);
        }

        @Override
        public long lockOwner(long threadId) {
            return SYSTEM.lockOwner(threadId);
        }
    }

    private static final GateConfig CONFIG = new GateConfig(5_000, 1_000_000, 1_000_000, 2_000_000, 60_000_000_000L, 100_000_000L);

    private final List<String> reports = Collections.synchronizedList(new ArrayList<>());
    private PluginGate<String> gate = new PluginGate<>(CONFIG, reports::add);

    @AfterEach
    void releaseEveryone() {
        gate.close();
    }

    private static Task start(String name, Body body) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                body.run();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return new Task(thread, done);
    }

    private static void until(BooleanSupplier condition) {
        while (!condition.getAsBoolean()) {
            LockSupport.parkNanos(200_000);
        }
    }

    private void untilState(String thread, String state) {
        until(() -> gate.dump().contains(thread + "［" + state));
    }

    private void assertFree() {
        assertTrue(gate.dump().startsWith("權杖：null，獨占：null"), gate::dump);
    }

    @Test
    void 只計算自己用獨占停住其他人的時間() throws Exception {
        start("全域", () -> {
            gate.startStopCount();
            gate.beginRegion("全域");
            gate.enter("甲");
            Thread.sleep(30);
            gate.exit();
            gate.safepoint();
            assertEquals(0L, gate.endStopCount());
            gate.startStopCount();
            for (int i = 0; i < 2; i++) {
                gate.enterExclusive("甲");
                Thread.sleep(30);
                gate.exitExclusive();
                gate.safepoint();
            }
            long before = System.nanoTime();
            Thread.sleep(30);
            gate.endRegion();
            long stopped = gate.endStopCount();
            assertTrue(stopped >= 60_000_000L && gate.releasedAt() - before <= 0L, "停住 " + stopped);
            // 沒有要求計時的時候不算
            gate.beginRegion("全域");
            gate.enterExclusive("甲");
            gate.exitExclusive();
            gate.endRegion();
            assertEquals(stopped, gate.endStopCount());
            gate.startStopCount();
            assertEquals(0L, gate.endStopCount());
        }).join();
    }

    @Test
    void reentrantCallsKeepTheTokenUntilTheOutermostExit() throws Exception {
        gate.beginRegion("甲");
        gate.enter("外層");
        gate.enter("內層");
        Task other = start("乙", () -> {
            gate.enter("另一個");
            gate.exit();
        });
        untilState("乙", "QUEUED");
        gate.exit();
        assertFalse(other.done.isDone());
        gate.exit();
        other.join();
        gate.endRegion();
        assertFree();
        assertEquals(1, gate.stats().get("內層").calls());
        assertTrue(gate.stats().get("內層").blockedNanos() > 0);
    }

    @Test
    void mismatchedCallsAreReportedWithoutKeepingTheToken() {
        assertThrows(IllegalStateException.class, gate::exit);
        assertThrows(IllegalStateException.class, gate::endRegion);
        gate.enterExclusive("外掛");
        assertThrows(IllegalStateException.class, gate::exit);
        assertFree();

        gate.beginRegion("甲");
        gate.enter("漏掉離開");
        assertThrows(IllegalStateException.class, () -> gate.beginRegion("乙"));
        String message = assertThrows(IllegalStateException.class, gate::endRegion).getMessage();
        assertTrue(message.contains("漏掉離開"), message);
        assertFree();
        assertThrows(IllegalStateException.class, () -> gate.touchForeign("乙"));
    }

    @Test
    void exclusiveIsKeptUntilTheUnitEnds() throws Exception {
        gate.beginRegion("甲");
        gate.enter("外掛");
        assertFalse(gate.isExclusive());
        gate.touchForeign("甲");
        assertFalse(gate.isExclusive());
        gate.touchForeign("乙");
        gate.exit();
        assertTrue(gate.isExclusive());
        AtomicBoolean started = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            started.set(true);
            gate.endRegion();
        });
        untilState("乙", "CLEAN");
        gate.enter("同一個單位的第二個事件");
        gate.exit();
        assertTrue(gate.isExclusive());
        assertFalse(started.get());
        gate.safepoint();
        other.join();
        assertFalse(gate.isExclusive());
        gate.endRegion();
        assertFree();
    }

    @Test
    void safepointInsidePluginCodeDoesNothing() throws Exception {
        gate.beginRegion("甲");
        gate.enter("外掛");
        gate.touchForeign("乙");
        gate.safepoint();
        assertTrue(gate.isExclusive());
        gate.exit();
        gate.safepoint();

        gate.enter("外掛");
        Task reserve = start("排程", () -> {
            gate.enterExclusive("工作");
            gate.exitExclusive();
        });
        untilState("排程", "RESERVING");
        gate.safepoint();
        assertFalse(reserve.done.isDone());
        gate.exit();
        gate.safepoint();
        reserve.join();
        gate.endRegion();
        assertFree();
    }

    @Test
    void aRegionWaitingForItsEventCanBeAccessedAndFollowsTheMovedObject() throws Exception {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        gate.beginRegion("甲");
        assertFalse(gate.enter("甲外掛"));
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            assertTrue(gate.enter("乙外掛"), "等待期間有別的外掛執行過");
            order.add("乙的處理函式");
            gate.exit();
            gate.checkOwned();
            assertTrue(gate.mayAccess("丙"), "對象可能被甲移到丙");
            order.add("乙的核心");
            gate.safepoint();
            assertFalse(gate.isExclusive());
            assertFalse(gate.enter("乙外掛"), "沒有等待");
            assertFalse(gate.isExclusive(), "記號只到工作單位結束");
            gate.exit();
            gate.endRegion();
        });
        untilState("乙", "QUEUED");
        assertFalse(gate.touchForeign("乙"));
        assertTrue(gate.mayAccess("乙"));
        order.add("甲存取乙");
        gate.exit();
        gate.endRegion();
        other.join();
        assertEquals(List.of("甲存取乙", "乙的處理函式", "乙的核心"), order);
        assertEquals(1, gate.stats().get("乙外掛").followBorrows());
        assertEquals(1, gate.stats().get("乙外掛").borrows());
        assertFree();
    }

    /** 只用 mayAccess 也算存取過：宣告過一個區域之後，核心可能直接走到另一個區域。 */
    @Test
    void onlyRegionsThatWereReallyAccessedFollow() throws Exception {
        for (boolean accessed : new boolean[] {false, true}) {
            gate = new PluginGate<>(CONFIG, reports::add);
            gate.beginRegion("甲");
            gate.enter("甲外掛");
            Task other = start("乙", () -> {
                gate.beginRegion("乙");
                assertTrue(gate.enter("乙外掛"));
                assertEquals(accessed, gate.isExclusive());
                gate.exit();
                gate.endRegion();
            });
            untilState("乙", "QUEUED");
            gate.touchGlobal();
            gate.touchForeign("丙");
            if (accessed) {
                assertTrue(gate.mayAccess("乙"));
            }
            gate.exit();
            gate.endRegion();
            other.join();
            assertFree();
        }
    }

    @Test
    void heldTokenIsKeptUntilTheUnitEnds() throws Exception {
        AtomicBoolean entered = new AtomicBoolean();
        gate.beginRegion("甲");
        assertFalse(gate.holdToken("離線"));
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            gate.enter("外掛");
            entered.set(true);
            gate.exit();
            gate.endRegion();
        });
        untilState("乙", "QUEUED");
        assertFalse(gate.enter("外掛"));
        assertFalse(gate.holdToken("巢狀"));
        gate.exit();
        gate.checkOwned();
        assertFalse(gate.isExclusive());
        Thread.sleep(20);
        assertFalse(entered.get(), "單位還沒結束");
        gate.safepoint();
        other.join();
        assertEquals(1, gate.stats().get("離線").holds());

        gate.holdToken("離線");
        gate.touchForeign("丙");
        gate.safepoint();
        assertFalse(gate.isExclusive());
        gate.holdToken("離線");
        gate.endRegion();
        assertFree();
        assertFalse(gate.holdToken("離線"));
        assertFree();
    }

    @Test
    void tryingToKeepTheTokenNeverWaits() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            gate.enter("外掛");
            held.countDown();
            release.await();
            gate.exit();
            gate.endRegion();
        });
        held.await();
        gate.beginRegion("甲");
        assertFalse(gate.tryKeepToken("原生", 1_000_000_000L));
        assertFalse(gate.hasToken());
        release.countDown();
        other.join();
        assertTrue(gate.tryKeepToken("原生", 1_000_000_000L));
        assertTrue(gate.tryKeepToken("原生", 1_000_000_000L));
        gate.touchForeign("丙");
        gate.safepoint();
        assertFree();
        gate.endRegion();
        assertFalse(gate.tryKeepToken("沒有區域", 1_000_000_000L));
        assertFree();
    }

    /** 區域裡的外掛在等全域做完一件事，而那件事要先停住這個區域。只有願意放棄的人才解得開。 */
    @Test
    void reservingGivesUpWhenARegionWaitsForTheCaller() throws Exception {
        CompletableFuture<String> result = new CompletableFuture<>();
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger ticks = new AtomicInteger();
        Task stuck = start("乙", () -> {
            gate.beginRegion("乙");
            waiting.countDown();
            assertEquals("放棄", result.get());
            gate.safepoint();
            gate.endRegion();
        });
        waiting.await();
        Task other = start("丙", () -> {
            gate.beginRegion("丙");
            while (!stop.get()) {
                gate.safepoint();
                ticks.incrementAndGet();
                Thread.sleep(1);
            }
            gate.endRegion();
        });
        until(() -> ticks.get() > 0);
        gate.beginRegion("全域");
        List<PluginGate.Running<String>> seen = new ArrayList<>();
        assertFalse(gate.reserve("指令", (waited, running) -> {
            seen.clear();
            seen.addAll(running);
            return waited >= 50_000_000L && running.size() == 1; // 丙可能還沒走到可以停的地方
        }));
        assertEquals(List.of(new PluginGate.Running<>(stuck.thread(), "乙")), seen);
        assertFree();
        int before = ticks.get();
        until(() -> ticks.get() > before); // 其他區域立刻繼續
        result.complete("放棄");
        stuck.join();
        // 不再有人卡住，下一次照常取得，並保留到工作單位結束
        assertTrue(gate.reserve("指令", (waited, running) -> false));
        gate.enterExclusive("指令");
        gate.touchForeign("丙");
        gate.exitExclusive();
        assertTrue(gate.isExclusive());
        gate.safepoint();
        assertFree();
        gate.endRegion();
        stop.set(true);
        other.join();
    }

    /** 已經持有權杖，或沒有在執行區域時也一樣；放棄之後不留下任何東西。 */
    @Test
    void reservingGivesUpWithATokenOrWithoutARegion() throws Exception {
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Task stuck = start("乙", () -> {
            gate.beginRegion("乙");
            waiting.countDown();
            release.await();
            gate.safepoint();
            gate.endRegion();
        });
        waiting.await();
        PluginGate.Patience<String> patience = (waited, running) -> waited >= 20_000_000L;
        assertFalse(gate.reserve("啟動", patience));
        assertFree();
        gate.beginRegion("全域");
        assertTrue(gate.tryKeepToken("原生", 1_000_000_000L));
        assertFalse(gate.reserve("指令", patience));
        assertTrue(gate.hasToken() && !gate.isExclusive());
        gate.enter("外掛");
        assertFalse(gate.reserve("指令", patience));
        assertFalse(gate.reserve("指令", (waited, running) -> {
            throw new IllegalStateException("判斷時出錯");
        }));
        gate.exit();
        gate.safepoint();
        assertFree();
        gate.endRegion();
        release.countDown();
        stuck.join();
        assertTrue(gate.reserve("啟動", patience));
        gate.enterExclusive("啟動");
        gate.exitExclusive();
        assertFree();
    }

    @Test
    void reportsOnceWhenABorrowerKeepsEveryoneStopped() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            while (!stop.get()) {
                gate.safepoint();
                Thread.sleep(1);
            }
            gate.endRegion();
        });
        gate.beginRegion("甲");
        assertTrue(gate.tryKeepToken("原生", 5_000_000_000L));
        gate.touchForeign("乙");
        Thread.sleep(500);
        assertEquals(List.of(), reports);
        Thread.sleep(1000);
        assertEquals(1, reports.size(), reports::toString);
        assertTrue(reports.getFirst().contains("原生") && reports.getFirst().contains("borrow-regions"), reports::toString);
        gate.safepoint();
        stop.set(true);
        other.join();
        gate.endRegion();
    }

    @Test
    void doesNotBlameABorrowerForTheTimeBeforeIt() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            while (!stop.get()) {
                gate.safepoint();
                Thread.sleep(1);
            }
            gate.endRegion();
        });
        gate.beginRegion("甲");
        gate.enter("排隊");
        gate.touchForeign("乙");
        gate.exit();
        gate.keepToken("原生", 5_000_000_000L);
        Thread.sleep(300);
        assertEquals(List.of(), reports);
        Thread.sleep(1200);
        assertEquals(1, reports.size(), reports::toString);
        long millis = Long.parseLong(reports.getFirst().replaceAll("(?s).*已經停住其他區域 (\\d+) ms.*", "$1"));
        assertTrue(millis < 10_000L, reports::toString);
        gate.safepoint();
        stop.set(true);
        other.join();
        gate.endRegion();
    }

    @Test
    void keptTokenCoversLaterEventsOfTheSameUnit() throws Exception {
        AtomicBoolean entered = new AtomicBoolean();
        gate.beginRegion("甲");
        assertFalse(gate.keepToken("漏斗"));
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            gate.enter("外掛");
            entered.set(true);
            gate.exit();
            gate.endRegion();
        });
        untilState("乙", "QUEUED");
        for (int i = 0; i < 2; i++) {
            assertFalse(gate.enter("外掛"));
            assertFalse(gate.keepToken("巢狀"));
            gate.exit();
            assertFalse(gate.keepToken("漏斗"));
        }
        assertFalse(gate.isExclusive());
        gate.enter("外掛");
        gate.touchForeign("丙");
        gate.exit();
        assertFalse(gate.keepToken("漏斗"));
        gate.checkOwned();
        assertTrue(gate.mayAccess("丙"), "先取得權杖不會結束前一段操作");
        Thread.sleep(20);
        assertFalse(entered.get(), "單位還沒結束");
        gate.safepoint();
        assertFalse(gate.isExclusive());
        other.join();
        assertEquals(1, gate.stats().get("漏斗").holds());

        // 只在外掛程式碼內要求過，離開後就歸還
        gate.enter("外掛");
        gate.keepToken("巢狀");
        gate.exit();
        assertFree();
        // 沒有別人在等，安全點也要歸還
        gate.keepToken("漏斗");
        gate.safepoint();
        assertFree();
        gate.keepToken("漏斗");
        gate.endRegion();
        assertFree();
        assertFalse(gate.keepToken("沒有區域"));
        assertFree();
    }

    /** 只替一個步驟取得的權杖做完就歸還，同一個工作單位後面的步驟不擋住別人。 */
    @Test
    void keptTokenCanBeReleasedBeforeTheUnitEnds() throws Exception {
        AtomicBoolean entered = new AtomicBoolean();
        gate.beginRegion("甲");
        assertFalse(gate.isKept());
        gate.keepToken("載入");
        assertTrue(gate.isKept());
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            gate.enter("外掛");
            entered.set(true);
            gate.exit();
            gate.endRegion();
        });
        untilState("乙", "QUEUED");
        gate.enter("外掛");
        gate.keepToken("巢狀");
        gate.releaseToken(); // 還在外掛裡，不可以歸還
        assertTrue(gate.hasToken());
        gate.exit();
        assertTrue(gate.isKept());
        assertFalse(entered.get());
        gate.releaseToken();
        assertFalse(gate.isKept());
        other.join(); // 甲的工作單位還沒結束
        assertTrue(entered.get());
        assertFree();
        gate.releaseToken(); // 沒有持有時什麼都不做
        gate.endRegion();
        assertFree();
    }

    /** 這一步裡取得過獨占，核心剩下的操作還要靠它，所以留到工作單位結束。 */
    @Test
    void releasingKeepsAnExclusiveRightUntilTheUnitEnds() throws Exception {
        gate.beginRegion("甲");
        gate.keepToken("載入");
        gate.enter("外掛");
        gate.touchForeign("丙");
        gate.exit();
        gate.releaseToken();
        assertTrue(gate.isExclusive());
        assertTrue(gate.mayAccess("丙"));
        gate.safepoint();
        assertFree();
        gate.endRegion();
    }

    /** 權利是從卡在鎖上的甲暫時轉來的：乙歸還這一步時要還給甲，不可以交給別人。 */
    @Test
    void releasingAnOvertakenRightGivesItBackToTheOwner() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicBoolean released = new AtomicBoolean();
        AtomicBoolean third = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            entered.await();
            gate.keepToken("載入");
            assertTrue(gate.hasToken(), "甲卡在乙的鎖上，先讓乙做完");
            released.set(true);
            gate.releaseToken();
            assertFalse(gate.hasToken());
            lock.unlock();
            gate.endRegion();
        });
        locked.await();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        entered.countDown();
        untilState("乙", "QUEUED");
        Task last = start("丙", () -> {
            gate.beginRegion("丙");
            gate.enter("丙外掛");
            third.set(true);
            gate.exit();
            gate.endRegion();
        });
        untilState("丙", "QUEUED");
        lock.lock();
        lock.unlock();
        gate.checkOwned();
        assertTrue(released.get());
        assertTrue(gate.hasToken(), "權利還給甲");
        assertFalse(third.get(), "排在後面的不可以先執行");
        gate.exit();
        gate.endRegion();
        other.join();
        last.join();
        assertTrue(third.get());
        assertFree();
    }

    @Test
    void waitingToKeepTheTokenIsLikeWaitingForAnEvent() throws Exception {
        for (boolean touched : new boolean[] {false, true}) {
            gate = new PluginGate<>(CONFIG, reports::add);
            gate.beginRegion("甲");
            gate.enter("甲外掛");
            Task other = start("乙", () -> {
                gate.beginRegion("乙");
                assertTrue(gate.keepToken("漏斗"));
                assertEquals(touched, gate.isExclusive());
                assertEquals(touched, gate.mayAccess("丙"), "對象可能被移到丙");
                assertFalse(gate.enter("乙外掛"));
                gate.exit();
                assertEquals(touched, gate.mayAccess("丙"));
                gate.safepoint();
                assertFalse(gate.isExclusive());
                gate.endRegion();
            });
            untilState("乙", "QUEUED");
            gate.touchForeign(touched ? "乙" : "丙");
            gate.exit();
            gate.endRegion();
            other.join();
            assertFree();
        }
    }

    /**
     * 乙的對象被甲移到丙，丙卻卡在鎖上。{@code owner} 是拿著鎖的人；丙要先走到可以停的地方，乙才能碰它的區域。
     */
    private void followsIntoARegionStuckOnALock(String owner, boolean indirect) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch enter = new CountDownLatch(1);
        CountDownLatch stuck = new CountDownLatch(1);
        AtomicReference<String> place = new AtomicReference<>("乙");
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        Task second = start("乙", () -> {
            gate.beginRegion("乙");
            if (owner.equals("乙")) {
                lock.lock();
                locked.countDown();
            }
            enter.await();
            assertTrue(gate.enter("乙外掛"));
            order.add("乙的處理函式");
            assertTrue(gate.isExclusive());
            assertEquals(owner.equals("丁") ? "戊" : "丙", place.get());
            assertEquals(!owner.equals("乙"), gate.mayAccess(place.get()));
            gate.exit();
            if (owner.equals("乙")) {
                lock.unlock();
            }
            gate.endRegion();
        });
        Task holder = start("丁", () -> {
            if (owner.equals("丁")) {
                gate.beginRegion("丁");
                lock.lock();
                locked.countDown();
                untilState("乙", "QUEUED");
                gate.enter("丁外掛");
                order.add("丁的處理函式");
                // 插隊的外掛又把乙的對象從丙搬到戊
                assertFalse(gate.touchForeign("乙"));
                gate.touchForeign("戊");
                place.set("戊");
                gate.exit();
                lock.unlock();
                gate.endRegion();
            } else if (owner.equals("外人")) {
                lock.lock();
                locked.countDown();
                stuck.await();
                Thread.sleep(50);
                order.add("外人放開");
                lock.unlock();
            }
        });
        locked.await();
        enter.countDown();
        untilState("乙", "QUEUED");
        if (owner.equals("丁")) {
            untilState("丁", "QUEUED");
        }
        ReentrantLock middle = new ReentrantLock();
        ReentrantLock wanted = indirect ? middle : lock;
        CountDownLatch listed = new CountDownLatch(1);
        CountDownLatch relaying = new CountDownLatch(indirect ? 1 : 0);
        Task relay = start("己", () -> {
            if (indirect) {
                listed.await();
                gate.beginRegion("己");
                middle.lock();
                relaying.countDown();
                lock.lock();
                lock.unlock();
                middle.unlock();
                gate.endRegion();
            }
        });
        Task third = start("丙", () -> {
            if (owner.equals("外人")) {
                until(() -> gate.exclusiveThread() != null);
            }
            gate.beginRegion("丙");
            listed.countDown();
            relaying.await();
            wanted.lock();
            wanted.unlock();
            gate.checkOwned();
            order.add("丙的核心");
            gate.safepoint();
            gate.endRegion();
        });
        if (!owner.equals("外人")) {
            until(() -> wanted.hasQueuedThreads() && lock.hasQueuedThreads());
        }
        // 外人不歸協調器管，要等它放開才算停住，所以丙還沒卡住之前就先取得
        gate.touchForeign("乙");
        place.set("丙");
        if (owner.equals("外人")) {
            untilState("丙", "CLEAN");
        }
        // 等得夠久，權杖才會照順序先給乙
        Thread.sleep(5);
        gate.exit();
        gate.endRegion();
        until(() -> lock.hasQueuedThreads() || !lock.isLocked());
        stuck.countDown();
        second.join();
        holder.join();
        third.join();
        relay.join();
        GateStats.Snapshot stats = gate.stats().get("乙外掛");
        assertEquals(1, stats.followBorrows());
        assertEquals(owner.equals("乙") ? 1 : 0, stats.stuckFollows());
        assertEquals(owner.equals("丁") ? 1 : 0, stats.advances());
        switch (owner) {
            case "丁" -> assertEquals(List.of("丁的處理函式", "丙的核心", "乙的處理函式"), order);
            case "外人" -> assertEquals(List.of("外人放開", "丙的核心", "乙的處理函式"), order);
            default -> {
                until(() -> !reports.isEmpty());
                String report = reports.getFirst();
                assertTrue(report.contains("丙 停在操作中途") && report.contains("乙 手上的鎖")
                    && report.contains(ReentrantLock.class.getName()), report);
            }
        }
        assertFree();
    }

    @Test
    void followingLetsAQueuedLockOwnerFinishFirst() throws Exception {
        followsIntoARegionStuckOnALock("丁", false);
    }

    /** 丙等己手上的鎖，己又在等丁手上的鎖。要讓的是最後面的丁。 */
    @Test
    void followingLetsTheLastLockOwnerInTheChainFinishFirst() throws Exception {
        followsIntoARegionStuckOnALock("丁", true);
    }

    /**
     * 丁的處理函式卡在乙手上的鎖，權杖先轉給乙。乙要跟過去時又遇到丙卡在戊手上的鎖，這時不可以把權杖再交給戊：
     * 丁還在處理函式中途，只有解開鎖循環需要的人可以先走。
     */
    @Test
    void rightsMovedByALockAreNotPassedToAnUnrelatedPlugin() throws Exception {
        ReentrantLock mine = new ReentrantLock();
        ReentrantLock unrelated = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(2);
        CountDownLatch enterSecond = new CountDownLatch(1);
        CountDownLatch enterLast = new CountDownLatch(1);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        List<Task> tasks = new ArrayList<>();
        tasks.add(start("戊", () -> {
            gate.beginRegion("戊");
            unrelated.lock();
            locked.countDown();
            enterLast.await();
            gate.enter("戊外掛");
            order.add("戊");
            gate.exit();
            unrelated.unlock();
            gate.endRegion();
        }));
        tasks.add(start("乙", () -> {
            gate.beginRegion("乙");
            mine.lock();
            locked.countDown();
            enterSecond.await();
            gate.enter("乙外掛");
            order.add("乙");
            gate.exit();
            mine.unlock();
            gate.endRegion();
        }));
        locked.await();
        tasks.add(start("丙", () -> {
            gate.beginRegion("丙");
            unrelated.lock();
            unrelated.unlock();
            gate.checkOwned();
            gate.endRegion();
        }));
        // 丙要比丁先登記，才會先查到丙
        until(unrelated::hasQueuedThreads);
        tasks.add(start("丁", () -> {
            gate.beginRegion("丁");
            gate.enter("丁外掛");
            mine.lock();
            mine.unlock();
            gate.checkOwned();
            order.add("丁");
            gate.exit();
            gate.endRegion();
        }));
        untilState("丁", "QUEUED");
        enterSecond.countDown();
        untilState("乙", "QUEUED");
        enterLast.countDown();
        untilState("戊", "QUEUED");
        gate.touchForeign("乙");
        // 等得夠久，權杖才會照順序先給丁
        Thread.sleep(5);
        gate.exit();
        gate.endRegion();
        for (Task task : tasks) {
            task.join();
        }
        assertEquals(List.of("乙", "丁", "戊"), order);
        assertEquals(1, gate.stats().get("乙外掛").stuckFollows());
        assertFree();
    }

    @Test
    void followingWaitsForAnUnmanagedLockOwner() throws Exception {
        followsIntoARegionStuckOnALock("外人", false);
    }

    @Test
    void followingWithTheLockInMyHandsIsReported() throws Exception {
        followsIntoARegionStuckOnALock("乙", false);
    }

    /** 拿鎖的人不斷再上鎖排隊，每一輪都有人卡住。跟過去的人不可以一直讓下去。 */
    @Test
    void followingEndsEvenIfSomeoneIsAlwaysStuck() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        // 只看讓了幾次，不看花多久。電腦忙的時候可能好幾秒都沒排到，時間長短證明不了什麼
        BooleanSupplier bounded = () -> {
            // 分兩次讀，而且先讀讓過的次數，才不會因為中間又開始一次而誤判
            long advances = gate.stats().get("乙外掛").advances();
            return advances <= 8 * gate.stats().get("乙外掛").followBorrows();
        };
        List<Task> tasks = new ArrayList<>();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        Task follower = start("乙", () -> {
            for (int i = 0; i < 3 && !stop.get(); i++) {
                gate.beginRegion("乙");
                gate.enter("乙外掛");
                assertTrue(gate.dump().startsWith("權杖：乙"));
                gate.exit();
                gate.endRegion();
            }
        });
        untilState("乙", "QUEUED");
        for (int i = 0; i < 3; i++) {
            ReentrantLock lock = new ReentrantLock();
            String name = "鎖" + i;
            tasks.add(start(name + "的擁有者", () -> {
                while (!stop.get()) {
                    gate.beginRegion(name + "甲");
                    lock.lock();
                    gate.enter("持鎖外掛");
                    try {
                        gate.touchForeign("乙");
                    } catch (CrossRegionConflictException ignored) {
                        // 權利可能是因為鎖轉來的
                    }
                    gate.exit();
                    lock.unlock();
                    gate.endRegion();
                    if (!bounded.getAsBoolean()) {
                        stop.set(true);
                    }
                }
            }));
            tasks.add(start(name + "的等待者", () -> {
                while (!stop.get()) {
                    gate.beginRegion(name + "乙");
                    for (int k = 0; k < 20; k++) {
                        lock.lock();
                        lock.unlock();
                        gate.checkOwned();
                    }
                    gate.endRegion();
                }
            }));
            // 都卡好了才開始，否則乙可能在他們上場之前就做完
            untilState(name + "的擁有者", "QUEUED");
            until(lock::hasQueuedThreads);
        }
        gate.touchForeign("乙");
        gate.exit();
        gate.endRegion();
        follower.join();
        stop.set(true);
        for (Task task : tasks) {
            task.join();
        }
        assertTrue(gate.stats().get("乙外掛").advances() > 0, "沒有人卡住，等於沒測到");
        assertTrue(bounded.getAsBoolean(), () -> gate.stats().toString());
        assertFree();
    }

    /**
     * 甲讀過別的區域之後卡在乙手上的鎖，只能讓乙先走。乙做完並歸還之後甲才醒來，這時權利都在，看不出中間發生過事，
     * 所以一定要告知；而且每一層外掛呼叫都要各自知道一次。
     */
    private void overtakenWhileStuck(String way, boolean unlockInside) throws Exception {
        ReentrantLock wanted = new ReentrantLock();
        ReentrantLock mine = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicBoolean done = new AtomicBoolean();
        Thread.currentThread().setName("甲");
        gate.beginRegion("甲");
        assertFalse(gate.enter("甲外掛"));
        mine.lock();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            wanted.lock();
            locked.countDown();
            switch (way) {
                case "QUEUED" -> {
                    entered.await();
                    gate.enter("乙外掛");
                    if (unlockInside) {
                        wanted.unlock();
                    }
                    gate.exit();
                }
                case "HELD" -> {
                    mine.lock();
                    mine.unlock();
                    gate.checkOwned();
                }
                default -> {
                    untilState("甲", "BORROWING");
                    gate.safepoint();
                }
            }
            if (!unlockInside) {
                wanted.unlock();
            }
            gate.safepoint();
            done.set(true);
            gate.endRegion();
        });
        locked.await();
        entered.countDown();
        if (way.equals("HELD")) {
            until(mine::hasQueuedThreads);
        } else if (way.equals("QUEUED")) {
            untilState("乙", "QUEUED");
        }
        assertFalse(gate.touchForeign("丙"));
        mine.unlock();
        untilState("乙", way);
        wanted.lock();
        wanted.unlock();
        // 手上沒有鎖就不會被放行，離開處理函式時停在 HELD 等甲
        untilState("乙", unlockInside ? "HELD" : "CLEAN");
        assertTrue(gate.isExclusive(), "乙已經歸還，甲看不出中間發生過事");

        assertTrue(gate.enter("巢狀"));
        assertFalse(gate.touchForeign("丙"), "這一層是之後才開始的");
        assertFalse(gate.keepToken("巢狀"));
        gate.exit();
        assertFalse(gate.keepToken("已經回報過"));
        assertTrue(gate.touchForeign("丙"), "內層知道了，外層還不知道");
        assertFalse(gate.touchForeign("丙"));
        gate.exit();
        assertTrue(gate.touchForeign("丙"), "核心剩下的步驟也要知道");
        assertFalse(gate.touchForeign("丙"));
        assertTrue(gate.enter("核心觸發的下一個事件"));
        gate.exit();
        assertFalse(gate.enter("再下一個"));
        gate.exit();
        gate.safepoint();
        gate.enter("下一個工作單位");
        assertFalse(gate.touchForeign("丙"));
        gate.exit();
        gate.endRegion();
        other.join();
        assertTrue(done.get());
        GateStats.Snapshot stats = gate.stats().get("甲外掛");
        assertEquals(way.equals("QUEUED") ? 1 : 0, stats.lockHandoffs());
        // 乙歸還之後還拿著鎖，就會再放行一次
        assertEquals(unlockInside ? 0 : 1, stats.lockPasses());
        assertFree();
    }

    @Test
    void overtakenByAQueuedThreadIsToldToEveryCaller() throws Exception {
        overtakenWhileStuck("QUEUED", false);
    }

    /** 歸還時已經沒有鎖，不會再放行一次，所以只有轉走權利的那一刻可以記錄。 */
    @Test
    void overtakenByAThreadThatUnlocksInsideItsPluginIsToldToEveryCaller() throws Exception {
        overtakenWhileStuck("QUEUED", true);
    }

    @Test
    void overtakenByAStoppedThreadIsToldToEveryCaller() throws Exception {
        overtakenWhileStuck("HELD", false);
    }

    @Test
    void overtakenByAThreadBetweenUnitsIsToldToEveryCaller() throws Exception {
        overtakenWhileStuck("CLEAN", false);
    }

    /**
     * 乙拿著甲要的鎖，被放行之後還沒放開鎖，又檢查了很多次。第一次已經查過鎖，之後不可以每次都重新等一段查鎖的間隔。
     * 甲在下一個工作單位不必再知道這件事。
     */
    @Test
    void aThreadLetThroughWithALockIsNotDelayedAgain() throws Exception {
        AtomicInteger sleeps = new AtomicInteger();
        gate = new PluginGate<>(CONFIG, reports::add, new Control() {
            @Override
            public void park(long nanos) {
                if (Thread.currentThread().getName().equals("乙")) {
                    sleeps.incrementAndGet();
                }
                super.park(nanos);
            }
        });
        ReentrantLock wanted = new ReentrantLock();
        ReentrantLock mine = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        mine.lock();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            wanted.lock();
            locked.countDown();
            mine.lock();
            mine.unlock();
            gate.checkOwned();
            int before = sleeps.get();
            for (int i = 0; i < 20; i++) {
                gate.checkOwned();
            }
            assertEquals(before, sleeps.get(), "已經放行過，又重新等了一次查鎖");
            wanted.unlock();
            gate.endRegion();
        });
        locked.await();
        until(mine::hasQueuedThreads);
        gate.touchForeign("丙");
        mine.unlock();
        untilState("乙", "HELD");
        wanted.lock();
        wanted.unlock();
        assertTrue(gate.keepToken("甲外掛"), "已經持有權杖，仍要告知有人前進過");
        assertFalse(gate.keepToken("甲外掛"));
        gate.exit();
        gate.safepoint();
        assertFalse(gate.enter("甲外掛"), "這是上一個工作單位的事");
        gate.exit();
        gate.endRegion();
        other.join();
        assertFree();
    }

    /** 甲的區域被碰過，但當時跟不過去。之後在處理函式中途觸發巢狀事件，不可以為了跟過去而放開獨占。 */
    @Test
    void nestedEventsDoNotGiveUpTheExclusive() throws Exception {
        ReentrantLock outer = new ReentrantLock();
        ReentrantLock inner = new ReentrantLock();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch outerLocked = new CountDownLatch(1);
        CountDownLatch woken = new CountDownLatch(1);
        AtomicInteger steps = new AtomicInteger();
        List<Task> tasks = List.of(start("先", () -> {
            outerLocked.await();
            gate.enter("先外掛");
            inside.countDown();
            untilState("甲", "QUEUED");
            gate.touchForeign("甲區");
            gate.exit();
        }), start("甲", () -> {
            gate.beginRegion("甲區");
            outer.lock();
            outerLocked.countDown();
            inside.await();
            until(outer::hasQueuedThreads);
            until(inner::isLocked);
            gate.enter("甲外掛");
            gate.touchForeign(null);
            inner.lock();
            inner.unlock();
            outer.unlock();
            untilState("丙", "HELD");
            woken.countDown();
            gate.enter("巢狀");
            assertEquals(0, steps.get(), "處理函式還沒結束，丙就往前走了");
            gate.exit();
            gate.exit();
            gate.endRegion();
        }), start("乙", () -> {
            inner.lock();
            until(() -> gate.exclusiveThread() != null && gate.exclusiveThread().getName().equals("甲"));
            gate.beginRegion("乙區");
            gate.keepToken("乙外掛");
            inner.unlock();
            woken.await();
            Thread.sleep(20);
            gate.endRegion();
        }), start("丙", () -> {
            outerLocked.await();
            gate.beginRegion("丙區");
            outer.lock();
            outer.unlock();
            gate.checkOwned();
            steps.incrementAndGet();
            gate.safepoint();
            gate.endRegion();
        }));
        for (Task task : tasks) {
            task.join();
        }
        assertEquals(1, steps.get());
        assertFree();
    }

    /** 每次放行都要計數；診斷隔一段時間才再輸出一次，但不是只有第一次。 */
    @Test
    void lettingAThreadBetweenUnitsPassWithItsLockIsCounted() throws Exception {
        AtomicLong ahead = new AtomicLong();
        gate = new PluginGate<>(CONFIG, reports::add, new Control() {
            @Override
            public long nanoTime() {
                return super.nanoTime() + ahead.get();
            }
        });
        ReentrantLock lock = new ReentrantLock();
        CyclicBarrier turn = new CyclicBarrier(2);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            for (int i = 0; i < 3; i++) {
                lock.lock();
                turn.await();
                untilState("甲", "BORROWING");
                gate.safepoint();
                lock.unlock();
                gate.safepoint();
                turn.await();
            }
            gate.endRegion();
        });
        Thread.currentThread().setName("甲");
        gate.beginRegion("甲");
        for (int i = 0; i < 3; i++) {
            gate.enter("甲外掛");
            turn.await();
            gate.touchForeign("乙");
            lock.lock();
            lock.unlock();
            assertTrue(gate.touchForeign("乙"));
            gate.exit();
            gate.safepoint();
            turn.await();
            int expected = i < 2 ? 1 : 2;
            until(() -> reports.size() >= expected);
            assertEquals(expected, reports.size());
            if (i == 1) {
                ahead.set(CONFIG.reportNanos());
            }
        }
        gate.endRegion();
        other.join();
        assertEquals(3, gate.stats().get("甲外掛").lockPasses());
        assertTrue(reports.stream().allMatch(text -> text.startsWith("乙 帶著鎖")), reports::toString);
        assertFree();
    }

    /** 甲從乙的鎖上醒來就離開，乙之後才歸還。權利不可以還給已經離開的人，否則再也沒有人放開。 */
    @Test
    void rightsAreNotReturnedToALenderThatLeft() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch left = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            entered.await();
            gate.enter("乙外掛");
            lock.unlock();
            left.await();
            gate.exit();
            gate.endRegion();
        });
        locked.await();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        entered.countDown();
        lock.lock();
        lock.unlock();
        gate.exit();
        gate.endRegion();
        left.countDown();
        other.join();
        assertFree();
    }

    /** 權利因為乙的鎖轉給乙之後，乙又要甲手上的鎖；甲要能拿回來先走。 */
    @Test
    void aLenderTakesTheRightsBackWhenItsLockIsNeeded() throws Exception {
        ReentrantLock first = new ReentrantLock();
        ReentrantLock second = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        Thread.currentThread().setName("甲");
        gate.beginRegion("甲");
        second.lock();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            first.lock();
            locked.countDown();
            entered.await();
            gate.enter("乙外掛");
            first.unlock();
            untilState("甲", "YIELDED");
            until(() -> !first.isLocked());
            second.lock();
            second.unlock();
            gate.checkOwned();
            order.add("乙");
            gate.exit();
            gate.endRegion();
        });
        locked.await();
        gate.enter("甲外掛");
        entered.countDown();
        first.lock();
        first.unlock();
        gate.checkOwned();
        order.add("甲");
        second.unlock();
        gate.exit();
        gate.endRegion();
        other.join();
        assertEquals(List.of("甲", "乙"), order);
        assertFree();
    }

    @Test
    void waitingForTheExclusiveGoesBeforeHoldingTheToken() throws Exception {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch waiting = new CountDownLatch(1);
        gate.beginRegion("甲");
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            waiting.countDown();
            untilState("丙", "RESERVING");
            assertTrue(gate.holdToken("離線"));
            order.add("乙");
            gate.endRegion();
        });
        waiting.await();
        Task reserved = start("丙", () -> {
            gate.enterExclusive("工作");
            order.add("丙");
            gate.exitExclusive();
        });
        untilState("乙", "CLAIMING");
        gate.safepoint();
        gate.endRegion();
        reserved.join();
        other.join();
        assertEquals(List.of("丙", "乙"), order);
        assertFree();
    }

    @Test
    void theTokenGoesToWhoeverWaitedLongEnough() throws Exception {
        gate = new PluginGate<>(new GateConfig(0, 0, 0, 60_000_000_000L, 60_000_000_000L, 100_000_000L), reports::add);
        AtomicBoolean entered = new AtomicBoolean();
        String first = Thread.currentThread().getName();
        gate.enter("甲外掛");
        Task other = start("乙", () -> {
            gate.enter("乙外掛");
            entered.set(true);
            // 電腦忙的時候乙可能在甲再次要求之前就做完，那樣甲本來就不必等
            untilState(first, "QUEUED");
            gate.exit();
        });
        untilState("乙", "QUEUED");
        Thread.sleep(2);
        gate.exit();
        assertTrue(gate.enter("甲外掛"), "不可以馬上又搶回來");
        assertTrue(entered.get());
        gate.exit();
        other.join();
        assertFree();
    }

    /** 沒有在執行區域的執行緒做不到這點，所以不可以有好幾條連續不斷地要求。 */
    @Test
    void regionsTakingTurnsWithTheExclusiveLetOthersRun() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        List<Task> greedy = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String name = "要求" + i;
            greedy.add(start(name, () -> {
                gate.beginRegion(name);
                while (!stop.get()) {
                    gate.safepoint();
                    gate.enterExclusive("指令");
                    gate.exitExclusive();
                }
                gate.endRegion();
            }));
        }
        until(() -> gate.stats().containsKey("指令") && gate.stats().get("指令").reserves() > 20);
        gate.beginRegion("旁邊");
        long before = gate.stats().get("指令").reserves();
        for (int i = 0; i < 50; i++) {
            LockSupport.parkNanos(20_000);
            gate.safepoint();
        }
        assertTrue(gate.stats().get("指令").reserves() > before);
        gate.endRegion();
        stop.set(true);
        for (Task task : greedy) {
            task.join();
        }
        assertFree();
    }

    /** 關閉伺服器時乙放棄等待而失去借來的獨占，其他區域已經在執行；歸還給甲時不可以再當成獨占。 */
    @Test
    void anExclusiveLostDuringShutdownIsNotReturned() throws Exception {
        ReentrantLock wanted = new ReentrantLock();
        ReentrantLock mine = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        mine.lock();
        Task lender = start("乙", () -> {
            gate.beginRegion("乙");
            wanted.lock();
            locked.countDown();
            untilState("甲", "RESERVING");
            gate.safepoint();
            gate.enter("乙外掛");
            assertTrue(gate.isExclusive());
            gate.close();
            assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("丁"));
            assertFalse(gate.isExclusive());
            gate.exit();
            wanted.unlock();
            gate.endRegion();
        });
        locked.await();
        Task running = start("丁", () -> {
            gate.beginRegion("丁");
            mine.lock();
            mine.unlock();
            gate.checkOwned();
            never.await();
            gate.endRegion();
        });
        until(mine::hasQueuedThreads);
        Thread.currentThread().setName("甲");
        gate.enterExclusive("甲外掛");
        assertTrue(gate.isExclusive());
        mine.unlock();
        untilState("丁", "HELD");
        wanted.lock();
        wanted.unlock();
        gate.checkOwned();
        assertFalse(gate.isExclusive(), "丁還在執行");
        gate.exitExclusive();
        never.countDown();
        lender.join();
        running.join();
        assertFree();
    }

    /** 關閉伺服器時放棄等待，流程仍要能做完，也不可以把沒拿到的權杖當成自己的。 */
    @Test
    void takingTheTokenEarlyGivesUpAfterClose() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        Task hung = start("卡住的外掛", () -> {
            gate.beginRegion("甲");
            gate.enter("卡住");
            never.await();
            gate.exit();
            gate.endRegion();
        });
        untilState("卡住的外掛", "RUNNING，區域 甲，外掛 卡住");
        gate.close();
        gate.beginRegion("乙");
        assertTrue(gate.keepToken("漏斗"));
        assertFalse(gate.dump().contains("保留到工作單位結束"), gate::dump);
        gate.enter("外掛");
        gate.exit();
        gate.safepoint();
        assertTrue(gate.holdToken("離線"));
        assertFalse(gate.dump().contains("保留到工作單位結束"), gate::dump);
        gate.enter("外掛");
        gate.exit();
        gate.endRegion();
        assertTrue(gate.dump().startsWith("權杖：卡住的外掛"), gate::dump);
        never.countDown();
        hung.join();
        assertFree();
    }

    @Test
    void waitingToHoldTheTokenIsBetweenUnits() throws Exception {
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            assertTrue(gate.holdToken("離線"));
            assertFalse(gate.isExclusive(), "沒有做到一半的操作，不必跟過去");
            assertFalse(gate.enter("乙外掛"));
            gate.exit();
            gate.endRegion();
        });
        untilState("乙", "CLAIMING");
        gate.touchForeign("乙");
        assertTrue(gate.mayAccess("乙"));
        Task reserved = start("丙", () -> {
            gate.enterExclusive("工作");
            assertTrue(gate.dump().contains("乙［CLAIMING"), "已經在等的預先獨占要先輪到");
            gate.exitExclusive();
        });
        untilState("丙", "RESERVING");
        gate.exit();
        gate.endRegion();
        reserved.join();
        other.join();
        assertFree();
    }

    /** 乙帶著鎖停在事件呼叫點，甲改乙的區域時卡在那把鎖上：只能讓乙先走，但要留下紀錄。 */
    @Test
    void goingOnWhileMyRegionMayBeHalfChangedIsReported() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            entered.await();
            assertTrue(gate.enter("乙外掛", new StringBuilder("事件")));
            assertFalse(gate.mayAccess("丙"), "甲可能在那裡做到一半");
            gate.exit();
            lock.unlock();
            gate.endRegion();
        });
        locked.await();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        entered.countDown();
        untilState("乙", "QUEUED");
        gate.touchForeign("乙");
        lock.lock();
        lock.unlock();
        gate.checkOwned();
        gate.exit();
        gate.endRegion();
        other.join();
        assertEquals(1, gate.stats().get("甲外掛").halfDone());
        assertEquals(1, gate.stats().get("甲外掛").lockHandoffs());
        until(() -> !reports.isEmpty());
        String report = reports.getFirst();
        assertTrue(report.contains("改到一半") && report.contains(ReentrantLock.class.getName())
            && report.contains("原因 java.lang.StringBuilder") && report.contains("外掛 甲外掛"), report);
        assertFree();
    }

    /** 取得獨占時乙卡在鎖上，之後醒來。甲要碰它的區域時，它只能走到下一個事件呼叫點，不可以執行外掛程式碼。 */
    @Test
    void anAwakenedThreadOnlyAdvancesToItsNextEvent() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        lock.lock();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            lock.unlock();
            gate.checkOwned();
            order.add("乙的核心");
            assertTrue(gate.enter("乙外掛"));
            order.add("乙的處理函式");
            gate.exit();
            gate.endRegion();
        });
        until(lock::hasQueuedThreads);
        assertFalse(gate.touchGlobal());
        lock.unlock();
        untilState("乙", "HELD");
        order.add("甲要碰乙");
        assertFalse(gate.mayAccess("乙"));
        assertTrue(gate.touchForeign("乙"), "乙前進過");
        order.add("甲存取乙");
        assertTrue(gate.isExclusive());
        gate.exit();
        gate.endRegion();
        other.join();
        assertEquals(List.of("甲要碰乙", "乙的核心", "甲存取乙", "乙的處理函式"), order);
        assertEquals(1, gate.stats().get("甲外掛").advances());
        assertFree();
    }

    @Test
    void threadsWithoutARegionCanUseBothRights() throws Exception {
        gate.enter("啟動");
        gate.touchForeign("甲");
        gate.touchForeign(null);
        assertTrue(gate.isExclusive());
        gate.exit();
        assertFalse(gate.isExclusive());
        gate.enterExclusive("啟動");
        gate.enter("巢狀");
        assertTrue(gate.isExclusive());
        gate.exit();
        gate.exitExclusive();
        gate.checkOwned();
        gate.safepoint();
        assertFree();
    }

    @Test
    void interruptedWaitersStillWait() throws Exception {
        gate.enter("持有者");
        AtomicBoolean inside = new AtomicBoolean();
        AtomicBoolean flag = new AtomicBoolean();
        Task waiter = start("等待者", () -> {
            gate.beginRegion("甲");
            gate.enter("外掛");
            inside.set(true);
            flag.set(Thread.currentThread().isInterrupted());
            gate.exit();
            gate.endRegion();
        });
        untilState("等待者", "QUEUED");
        waiter.thread.interrupt();
        Thread.sleep(30);
        assertFalse(inside.get());
        gate.exit();
        waiter.join();
        assertTrue(inside.get());
        assertTrue(flag.get(), "離開等待後要還原中斷旗標");
        assertFree();
    }

    @Test
    void tokenMovesWhenItsHolderNeedsALockIHold() throws Exception {
        lockCycle(false);
        lockCycle(true);
    }

    private void lockCycle(boolean throughAnotherThread) throws Exception {
        Object mine = new Object();
        ReentrantLock middle = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch holding = new CountDownLatch(1);
        List<String> order = new ArrayList<>();
        Task owner = start("鎖的主人", () -> {
            gate.beginRegion("甲");
            synchronized (mine) {
                locked.countDown();
                holding.await();
                gate.enter("乙外掛");
                order.add("鎖的主人");
                gate.exit();
            }
            gate.endRegion();
        });
        locked.await();
        // 不受管理的執行緒夾在中間，等待關係要能跨過它
        CountDownLatch between = new CountDownLatch(throughAnotherThread ? 1 : 0);
        Task link = start("中間", () -> {
            if (throughAnotherThread) {
                middle.lock();
                between.countDown();
                synchronized (mine) {
                    middle.unlock();
                }
            }
        });
        between.await();
        gate.enter("甲外掛");
        holding.countDown();
        if (throughAnotherThread) {
            middle.lock();
            middle.unlock();
        }
        synchronized (mine) {
            gate.checkOwned();
            order.add("權杖原本的持有者");
        }
        gate.exit();
        owner.join();
        link.join();
        assertEquals(List.of("鎖的主人", "權杖原本的持有者"), order);
        assertTrue(gate.stats().get("甲外掛").lockHandoffs() > 0);
        assertFree();
    }

    @Test
    void threadsStuckOnMyLockCountAsStopped() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch owned = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            locked.await();
            lock.lock();
            lock.unlock();
            gate.checkOwned();
            assertTrue(finished.get(), "醒來後要等獨占歸還");
            gate.endRegion();
        });
        gate.beginRegion("甲");
        gate.enter("外掛");
        lock.lock();
        locked.countDown();
        until(lock::hasQueuedThreads);
        gate.touchForeign("丙");
        assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("乙"));
        lock.unlock();
        untilState("乙", "HELD");
        finished.set(true);
        gate.exit();
        gate.endRegion();
        other.join();
        owned.countDown();
        assertFree();
    }

    @Test
    void wokenHolderWaitsForTheRightsToComeBack() throws Exception {
        wokenHolder(false);
    }

    @Test
    void wokenHolderCanLeaveWithoutTheRights() throws Exception {
        wokenHolder(true);
    }

    private void wokenHolder(boolean leave) throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        Task holder = start("甲", () -> {
            gate.beginRegion("甲");
            gate.enter("外掛");
            entered.countDown();
            locked.await();
            lock.lock();
            lock.unlock();
            if (leave) {
                gate.exit();
            } else {
                gate.checkOwned();
            }
            assertTrue(finished.get(), "碰自己的區域之前也要等權利還回來");
            if (!leave) {
                gate.exit();
            }
            gate.endRegion();
        });
        entered.await();
        gate.beginRegion("乙");
        lock.lock();
        locked.countDown();
        until(lock::hasQueuedThreads);
        gate.enter("外掛");
        gate.touchForeign("丙");
        gate.exit();
        lock.unlock();
        untilState("甲", leave ? "HELD" : "YIELDED");
        Thread.sleep(30);
        assertTrue(gate.isExclusive());
        finished.set(true);
        gate.safepoint();
        holder.join();
        gate.endRegion();
        assertFree();
    }

    @Test
    void theRegionOfALenderStuckOnMyLockIsRefused() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            entered.await();
            gate.enter("乙外掛");
            CrossRegionConflictException e =
                assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("甲"));
            assertEquals("乙外掛", e.plugin());
            assertTrue(gate.isExclusive(), "被拒絕之後仍持有權利，外掛才能繼續");
            gate.touchForeign("丙");
            gate.exit();
            lock.unlock();
            gate.endRegion();
        });
        locked.await();
        entered.countDown();
        untilState("乙", "QUEUED");
        lock.lock();
        lock.unlock();
        gate.checkOwned();
        gate.exit();
        gate.endRegion();
        other.join();
        assertEquals(1, gate.stats().get("乙外掛").conflicts());
        assertFree();
    }

    @Test
    void timedWaitsDoNotCountAsStopped() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        AtomicBoolean timedOut = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            locked.await();
            assertFalse(lock.tryLock(100, TimeUnit.MILLISECONDS));
            timedOut.set(true);
            gate.safepoint();
            gate.endRegion();
        });
        gate.beginRegion("甲");
        gate.enter("外掛");
        lock.lock();
        locked.countDown();
        until(lock::hasQueuedThreads);
        gate.touchForeign("丙");
        assertTrue(timedOut.get());
        lock.unlock();
        gate.exit();
        gate.endRegion();
        other.join();
        assertFree();
    }

    /** 甲在別的區域做到一半時卡在乙的鎖上；乙借到權利，但只能碰自己的區域。 */
    @Test
    void rightsMovedByALockDoNotReachRegionsTheHolderIsWorkingIn() throws Exception {
        for (String abroad : new String[] {"丙", null}) {
            gate = new PluginGate<>(CONFIG, reports::add);
            ReentrantLock lock = new ReentrantLock();
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch entered = new CountDownLatch(1);
            Task other = start("乙", () -> {
                gate.beginRegion("乙");
                lock.lock();
                locked.countDown();
                entered.await();
                gate.enter("乙外掛");
                assertTrue(gate.isExclusive());
                assertTrue(gate.mayAccess("乙"));
                // 這段期間區域可能合併，換一個識別物件也要擋
                for (String region : new String[] {"丙", "丁", null}) {
                    assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign(region));
                    assertFalse(gate.mayAccess(region));
                }
                gate.touchForeign("乙");
                gate.exit();
                lock.unlock();
                gate.endRegion();
            });
            locked.await();
            gate.beginRegion("甲");
            gate.enter("甲外掛");
            entered.countDown();
            untilState("乙", "QUEUED");
            gate.touchForeign(abroad);
            lock.lock();
            lock.unlock();
            gate.checkOwned();
            gate.exit();
            gate.safepoint();
            other.join();
            gate.enter("下一個工作單位");
            gate.touchForeign("丙");
            gate.exit();
            gate.endRegion();
            assertFree();
        }
    }

    @Test
    void accessFollowsWhoIsWorkingWhere() throws Exception {
        gate.beginRegion("甲");
        assertTrue(gate.mayAccess("甲"));
        assertFalse(gate.mayAccess("丙"));
        assertFalse(gate.mayAccess(null));
        gate.enter("甲外掛");
        assertFalse(gate.mayAccess("丙"));
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            lock.unlock();
            gate.endRegion();
        });
        until(lock::hasQueuedThreads);
        gate.touchForeign("丙");
        assertTrue(gate.mayAccess("丙"));
        assertTrue(gate.mayAccess(null));
        assertFalse(gate.mayAccess("乙"), "乙停在操作中途，不是停在事件呼叫點");
        lock.unlock();
        gate.exit();
        assertTrue(gate.mayAccess("丙"), "核心剩下的步驟還會用到");
        gate.safepoint();
        assertFalse(gate.mayAccess("丙"));
        gate.endRegion();
        assertFalse(gate.mayAccess("甲"));
        other.join();
        assertFree();
    }

    /** 沒有宣告就碰其他區域，權利轉走時別人會進到同一區。 */
    @Test
    void otherRegionsAreOffLimitsUntilDeclared() throws Exception {
        gate.beginRegion("甲");
        gate.enterExclusive("外掛");
        assertTrue(gate.isExclusive());
        assertTrue(gate.mayAccess("甲"));
        assertFalse(gate.mayAccess("丙"));
        assertFalse(gate.mayAccess(null));
        gate.touchForeign("丙");
        assertTrue(gate.mayAccess("丙"));
        assertTrue(gate.mayAccess(null));
        gate.exitExclusive();
        gate.safepoint();
        gate.enterExclusive("下一個工作單位");
        assertFalse(gate.mayAccess("丙"));
        gate.exitExclusive();
        gate.endRegion();
        assertFree();
    }

    /** 乙帶著鎖停在工作單位之間，甲已經宣告過它的區域；甲要那把鎖而放行乙之後，先前的宣告就不算數。 */
    @Test
    void aDeclaredRegionThatWentOnMustBeDeclaredAgain() throws Exception {
        ReentrantLock wanted = new ReentrantLock();
        CountDownLatch ready = new CountDownLatch(1);
        AtomicBoolean go = new AtomicBoolean();
        AtomicBoolean finished = new AtomicBoolean();
        Task second = start("乙", () -> {
            gate.beginRegion("乙");
            wanted.lock();
            ready.countDown();
            while (!go.get()) {
                gate.safepoint();
            }
            wanted.unlock();
            gate.checkOwned();
            finished.set(true);
            gate.safepoint();
            gate.endRegion();
        });
        gate.beginRegion("甲");
        ready.await();
        gate.enter("甲外掛");
        gate.touchForeign("乙");
        assertTrue(gate.mayAccess("乙"));
        assertFalse(gate.touchForeign("乙"));
        go.set(true);
        wanted.lock();
        wanted.unlock();
        untilState("乙", "HELD");
        assertFalse(finished.get());
        assertFalse(gate.mayAccess("乙"));
        assertTrue(gate.touchForeign("乙"));
        assertTrue(finished.get());
        assertTrue(gate.mayAccess("乙"));
        gate.exit();
        gate.endRegion();
        second.join();
        assertFree();
    }

    /** 乙因為甲要它手上的鎖而放行，之後又卡在丙的鎖上。丙要先執行外掛程式碼才會放手，所以只能拒絕甲，但不可以卡死。 */
    @Test
    void aReleasedRegionStuckOnAnotherLockIsRefused() throws Exception {
        ReentrantLock mine = new ReentrantLock();
        ReentrantLock wanted = new ReentrantLock();
        ReentrantLock another = new ReentrantLock();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch queue = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        Task third = start("丙", () -> {
            gate.beginRegion("丙");
            another.lock();
            ready.countDown();
            queue.await();
            gate.enter("丙外掛");
            gate.exit();
            another.unlock();
            gate.endRegion();
        });
        Task second = start("乙", () -> {
            ready.await();
            gate.beginRegion("乙");
            wanted.lock();
            until(mine::isLocked);
            mine.lock();
            mine.unlock();
            gate.checkOwned();
            wanted.unlock();
            another.lock();
            another.unlock();
            gate.checkOwned();
            finished.set(true);
            gate.safepoint();
            gate.endRegion();
        });
        gate.beginRegion("甲");
        ready.await();
        until(wanted::isLocked);
        mine.lock();
        until(mine::hasQueuedThreads);
        gate.enter("甲外掛");
        queue.countDown();
        untilState("丙", "QUEUED");
        gate.touchForeign("空");
        mine.unlock();
        untilState("乙", "HELD");
        wanted.lock();
        wanted.unlock();
        until(another::hasQueuedThreads);
        assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("乙"));
        assertFalse(finished.get());
        assertTrue(gate.isExclusive());
        gate.exit();
        gate.endRegion();
        second.join();
        third.join();
        assertFree();
    }

    /** 甲離開外掛後核心仍在丁區做到一半，權利因為鎖先轉到乙、再轉到丙；乙丙都不可以碰任何外區。 */
    @Test
    void everyLenderIsCheckedEvenAfterLeavingPluginCode() throws Exception {
        ReentrantLock first = new ReentrantLock();
        ReentrantLock second = new ReentrantLock();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(2);
        AtomicInteger refused = new AtomicInteger();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        Task third = start("丙", () -> {
            gate.beginRegion("丙");
            second.lock();
            locked.countDown();
            entered.await();
            gate.enter("丙外掛");
            for (String region : new String[] {"丁", "空", null}) {
                assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign(region));
                assertFalse(gate.mayAccess(region));
                refused.incrementAndGet();
            }
            gate.exit();
            second.unlock();
            gate.endRegion();
        });
        Task middle = start("乙", () -> {
            gate.beginRegion("乙");
            first.lock();
            locked.countDown();
            entered.await();
            gate.enter("乙外掛");
            second.lock();
            second.unlock();
            gate.checkOwned();
            assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("丁"));
            refused.incrementAndGet();
            gate.exit();
            first.unlock();
            gate.endRegion();
        });
        locked.await();
        entered.countDown();
        untilState("乙", "QUEUED");
        untilState("丙", "QUEUED");
        gate.touchForeign("丁");
        gate.exit();
        first.lock();
        first.unlock();
        gate.checkOwned();
        assertEquals(4, refused.get());
        assertTrue(gate.mayAccess("丁"));
        gate.endRegion();
        middle.join();
        third.join();
        assertFree();
    }

    /** 乙在查詢途中已經拿到鎖醒來：只看第一輪查到的等待關係會以為它還停著。 */
    @Test
    void staleLockChainsDoNotCountAsStopped() throws Exception {
        long between = Long.MAX_VALUE;
        AtomicInteger queries = new AtomicInteger();
        Thread[] both = new Thread[2];
        gate = new PluginGate<>(CONFIG, reports::add, new Control() {
            private boolean awake;

            @Override
            public long lockOwner(long threadId) {
                if (threadId == between) {
                    awake = true;
                    queries.incrementAndGet();
                    return both[0].threadId();
                }
                if (threadId != both[1].threadId() || awake) {
                    awake = false;
                    return NO_OWNER;
                }
                return between;
            }
        });
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch stop = new CountDownLatch(1);
        AtomicBoolean stopped = new AtomicBoolean();
        Task other = start("乙", () -> {
            both[1] = Thread.currentThread();
            gate.beginRegion("乙");
            ready.countDown();
            stop.await();
            stopped.set(true);
            gate.endRegion();
        });
        ready.await();
        Task owner = start("甲", () -> {
            both[0] = Thread.currentThread();
            gate.beginRegion("甲");
            gate.enter("外掛");
            gate.touchForeign("丙");
            assertTrue(stopped.get(), "乙還在執行就取得獨占");
            gate.exit();
            gate.endRegion();
        });
        until(() -> queries.get() > 3 || owner.done.isDone());
        stop.countDown();
        owner.join();
        other.join();
        assertFree();
    }

    @Test
    void reservingWithALockIsReported() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch entered = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            entered.await();
            gate.enterExclusive("乙外掛");
            gate.exitExclusive();
            lock.unlock();
            gate.endRegion();
        });
        locked.await();
        gate.beginRegion("甲");
        gate.enter("甲外掛");
        entered.countDown();
        untilState("乙", "RESERVING");
        gate.touchForeign("乙");
        lock.lock();
        lock.unlock();
        gate.checkOwned();
        gate.exit();
        gate.endRegion();
        other.join();
        until(() -> !reports.isEmpty());
        assertTrue(reports.getFirst().startsWith("乙 帶著鎖"), reports.getFirst());
        assertFree();
    }

    /** 診斷的接收者又呼叫協調器（例如記錄器觸發外掛），等待者仍要拿到權杖才能進入外掛。 */
    @Test
    void reportersMayCallBackIntoTheGate() throws Exception {
        CountDownLatch reported = new CountDownLatch(1);
        gate = new PluginGate<>(new GateConfig(0, 1_000_000, 1_000_000, 1_000_000, 20_000_000, 100_000_000), text -> {
            reports.add(text);
            reported.countDown();
            gate.enter("記錄");
            gate.exit();
        });
        gate.enter("很慢的外掛");
        AtomicBoolean owned = new AtomicBoolean();
        Task waiter = start("等待者", () -> {
            gate.enter("外掛");
            Thread.sleep(20);
            owned.set(gate.dump().startsWith("權杖：等待者"));
            gate.exit();
        });
        reported.await();
        gate.exit();
        waiter.join();
        assertTrue(owned.get(), "沒有權杖就進入外掛");
        gate.enter("之後");
        gate.exit();
        until(() -> gate.dump().startsWith("權杖：null，獨占：null"));
    }

    /** 建立診斷執行緒時還拿著內部的鎖，不可以執行到外掛的程式碼。 */
    @Test
    void reportingDoesNotRunPluginCode() throws Exception {
        gate = new PluginGate<>(new GateConfig(5_000, 1_000_000, 1_000_000, 2_000_000, 20_000_000L, 100_000_000L), reports::add);
        AtomicBoolean ran = new AtomicBoolean();
        InheritableThreadLocal<String> inherited = new InheritableThreadLocal<>() {
            @Override
            protected String childValue(String value) {
                ran.set(true);
                return value;
            }
        };
        CountDownLatch finish = new CountDownLatch(1);
        Task holder = start("甲", () -> {
            gate.enter("甲外掛");
            finish.await();
            gate.exit();
        });
        untilState("甲", "RUNNING");
        Task waiter = start("乙", () -> {
            inherited.set("值");
            gate.enter("乙外掛");
            gate.exit();
        });
        until(() -> !reports.isEmpty());
        finish.countDown();
        holder.join();
        waiter.join();
        assertFalse(ran.get());
    }

    @Test
    void aHungPluginDelaysShutdownOnlyOnce() throws Exception {
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch again = new CountDownLatch(1);
        AtomicBoolean released = new AtomicBoolean();
        Task hung = start("卡住", () -> {
            gate.enter("卡住");
            finish.await();
            gate.exit();
            gate.enter("恢復");
            again.countDown();
            Thread.sleep(30);
            released.set(true);
            gate.exit();
        });
        untilState("卡住", "RUNNING，區域 null，外掛 卡住");
        gate.close();
        long start = System.nanoTime();
        for (int i = 0; i < 30; i++) {
            gate.enter("停用");
            gate.exit();
            gate.enterExclusive("停用");
            gate.exitExclusive();
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis >= 90 && millis < 1000, "關閉伺服器時等了 " + millis + " ms");
        finish.countDown();
        again.await();
        gate.enter("停用");
        assertTrue(released.get(), "有進展之後要恢復排隊");
        gate.exit();
        hung.join();
        assertFree();
    }

    /** 恢復後沒有等待就取得別的區域，也算有進展。 */
    @Test
    void aHungPluginIsWaitedForAgainAfterItTouchesAnotherRegion() throws Exception {
        gate = new PluginGate<>(new GateConfig(5_000, 1_000_000, 1_000_000, 2_000_000, 60_000_000_000L, 400_000_000L), reports::add);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CountDownLatch touched = new CountDownLatch(1);
        AtomicBoolean working = new AtomicBoolean();
        Task hung = start("甲", () -> {
            gate.beginRegion("甲");
            gate.enter("外掛");
            gate.touchForeign("空");
            ready.countDown();
            resume.await();
            gate.touchForeign("乙");
            working.set(true);
            touched.countDown();
            Thread.sleep(50);
            working.set(false);
            gate.exit();
            gate.endRegion();
        });
        ready.await();
        gate.close();
        gate.beginRegion("乙");
        gate.checkOwned();
        gate.endRegion();
        assertTrue(gate.dump().contains("權杖：甲"), gate::dump);
        resume.countDown();
        touched.await();
        gate.beginRegion("乙");
        gate.checkOwned();
        assertFalse(working.get(), "甲還在乙區做到一半");
        gate.endRegion();
        hung.join();
        assertFree();
    }

    @Test
    void aHungRegionIsWaitedForAgainAfterItRecovers() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch recovered = new CountDownLatch(1);
        AtomicBoolean stop = new AtomicBoolean();
        Task region = start("乙", () -> {
            gate.beginRegion("乙");
            ready.countDown();
            finish.await();
            while (!stop.get()) {
                gate.safepoint();
                recovered.countDown();
                Thread.sleep(5);
            }
            gate.endRegion();
        });
        ready.await();
        gate.close();
        long start = System.nanoTime();
        for (int i = 0; i < 30; i++) {
            gate.enterExclusive("停用");
            assertFalse(gate.isExclusive());
            gate.exitExclusive();
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(millis >= 90 && millis < 1000, "關閉伺服器時等了 " + millis + " ms");
        finish.countDown();
        recovered.await();
        gate.enterExclusive("停用");
        assertTrue(gate.isExclusive(), "有進展之後要恢復排隊");
        gate.exitExclusive();
        stop.set(true);
        region.join();
        assertFree();
    }

    @Test
    void usedRightsMovedByALockAreKeptUntilTheUnitEnds() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch reserved = new CountDownLatch(1);
        Task other = start("乙", () -> {
            lock.lock();
            locked.countDown();
            reserved.await();
            gate.beginRegion("乙");
            gate.enter("乙外掛");
            gate.touchForeign("丙");
            gate.exit();
            assertTrue(gate.isExclusive(), "核心剩下的步驟可能還會用到丙區");
            gate.checkOwned();
            lock.unlock();
            gate.endRegion();
        });
        locked.await();
        gate.enterExclusive("甲外掛");
        reserved.countDown();
        lock.lock();
        lock.unlock();
        gate.checkOwned();
        assertTrue(gate.isExclusive());
        gate.exitExclusive();
        other.join();
        assertFree();
    }

    @Test
    void unmanagedThreadsDoNotWaitForTheExclusiveOwner() throws Exception {
        gate.enterExclusive("外掛");
        start("非同步工作", gate::checkOwned).join();
        gate.exitExclusive();
        assertFree();
    }

    @Test
    void brokenRegionNamesDoNotLoseTheWaiter() throws Exception {
        PluginGate<Object> broken = new PluginGate<>(new GateConfig(0, 1_000_000, 1_000_000, 1_000_000, 5_000_000, 0), text -> {
            reports.add(text);
            throw new AssertionError("診斷本身失敗");
        });
        broken.beginRegion(new Object() {
            @Override
            public String toString() {
                throw new StackOverflowError();
            }
        });
        broken.enter("持有者");
        Task waiter = start("等待者", () -> {
            broken.enter("外掛");
            broken.exit();
        });
        until(() -> reports.size() > 2);
        assertTrue(broken.dump().contains("StackOverflowError"));
        broken.exit();
        broken.endRegion();
        waiter.join();
        assertTrue(broken.dump().startsWith("權杖：null，獨占：null"), broken::dump);
    }

    @Test
    void shortWaitsLongAfterCloseStillTakeTurns() throws Exception {
        gate.close();
        Thread.sleep(150);
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        List<Task> tasks = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            tasks.add(start("外掛" + i, () -> {
                for (int k = 0; k < 500; k++) {
                    gate.enter("外掛");
                    most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    Thread.onSpinWait();
                    inside.decrementAndGet();
                    gate.exit();
                }
            }));
        }
        for (Task task : tasks) {
            task.join();
        }
        assertEquals(1, most.get());
    }

    /**
     * 乙帶著「等獨占歸還」的狀態走到安全點。歸還與改成停住若不是一步完成，甲會在中間以為乙還做到一半。
     */
    @Test
    void reachingASafepointIsOneStep() throws Exception {
        ReentrantLock outer = new ReentrantLock();
        ReentrantLock inner = new ReentrantLock();
        CountDownLatch outerLocked = new CountDownLatch(1);
        CountDownLatch innerLocked = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicBoolean armed = new AtomicBoolean();
        AtomicBoolean touched = new AtomicBoolean();
        AtomicInteger windows = new AtomicInteger();
        ThreadControl control = new Control() {
            @Override
            public boolean spin(BooleanSupplier awake, long nanos) {
                // 乙走進安全點後第一次放掉協調鎖
                if (Thread.currentThread().getName().equals("乙") && armed.compareAndSet(true, false)) {
                    windows.incrementAndGet();
                    released.countDown();
                    until(() -> touched.get() || gate.dump().contains("BORROWING"));
                }
                return super.spin(awake, nanos);
            }
        };
        gate = new PluginGate<>(CONFIG, reports::add, control);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            outer.lock();
            outerLocked.countDown();
            innerLocked.await();
            inner.lock();
            inner.unlock();
            gate.checkOwned();
            outer.unlock();
            armed.set(true);
            gate.safepoint();
            gate.endRegion();
        });
        Task owner = start("甲", () -> {
            outerLocked.await();
            gate.beginRegion("甲");
            gate.enter("外掛");
            inner.lock();
            innerLocked.countDown();
            until(inner::hasQueuedThreads);
            gate.touchForeign("丙");
            inner.unlock();
            untilState("乙", "HELD");
            outer.lock();
            outer.unlock();
            released.await();
            gate.touchForeign("乙");
            touched.set(true);
            gate.exit();
            gate.endRegion();
        });
        owner.join();
        other.join();
        assertEquals(1, windows.get());
        assertFree();
    }

    @Test
    void safepointGivesWayWhenTheOwnerNeedsMyLock() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch locked = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            until(() -> gate.dump().contains("RESERVING"));
            gate.safepoint();
            lock.unlock();
            gate.safepoint();
            gate.endRegion();
        });
        locked.await();
        gate.enterExclusive("工作");
        lock.lock();
        lock.unlock();
        gate.exitExclusive();
        other.join();
        until(() -> !reports.isEmpty());
        assertEquals(1, reports.size());
        assertTrue(reports.getFirst().startsWith("乙 帶著鎖"), reports.getFirst());
        assertFree();
    }

    @Test
    void closeReleasesWaitersAfterTheGracePeriod() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        Task hung = start("卡住的外掛", () -> {
            gate.beginRegion("甲");
            gate.enter("卡住");
            never.await();
        });
        untilState("卡住的外掛", "RUNNING，區域 甲，外掛 卡住");
        Task token = start("等權杖", () -> {
            gate.beginRegion("乙");
            gate.enter("外掛");
            assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("甲"));
            gate.touchForeign("乙");
            gate.exit();
            gate.endRegion();
        });
        untilState("等權杖", "QUEUED");
        Task reserve = start("等獨占", () -> {
            gate.enterExclusive("外掛");
            assertFalse(gate.isExclusive());
            gate.exitExclusive();
        });
        untilState("等獨占", "RESERVING");
        Task safe = start("等開始", () -> {
            gate.beginRegion("丙");
            gate.endRegion();
        });
        untilState("等開始", "CLEAN");
        gate.close();
        token.join();
        reserve.join();
        safe.join();
        gate.enter("關閉伺服器後");
        gate.exit();
        never.countDown();
        hung.join();
    }

    @Test
    void closeKeepsTheOrderDuringTheGracePeriod() throws Exception {
        gate = new PluginGate<>(GateConfig.DEFAULT, reports::add);
        gate.enter("持有者");
        AtomicBoolean released = new AtomicBoolean();
        Task waiter = start("等待者", () -> {
            gate.enter("外掛");
            assertTrue(released.get());
            gate.exit();
        });
        untilState("等待者", "QUEUED");
        gate.close();
        Thread.sleep(20);
        released.set(true);
        gate.exit();
        waiter.join();
        assertFree();
    }

    @Test
    void longWaitsAreReportedWithTheHolder() throws Exception {
        gate = new PluginGate<>(new GateConfig(0, 1_000_000, 1_000_000, 1_000_000, 20_000_000, 0), text -> {
            reports.add(text);
            throw new IllegalStateException("診斷本身失敗");
        });
        gate.enter("很慢的外掛");
        Task waiter = start("等待者", () -> {
            gate.enter("外掛");
            gate.exit();
        });
        until(() -> !reports.isEmpty());
        gate.exit();
        waiter.join();
        assertTrue(reports.getFirst().contains("外掛 很慢的外掛"), reports.getFirst());
        assertFree();
    }

    /** 醒得慢要反映在估計值上；自己時間到而醒來的不算。 */
    @Test
    void slowWakeupsAreMeasured() throws Exception {
        ThreadControl slow = new ThreadControl() {
            @Override
            public long nanoTime() {
                return SYSTEM.nanoTime();
            }

            @Override
            public boolean spin(BooleanSupplier awake, long nanos) {
                return awake.getAsBoolean();
            }

            @Override
            public void park(long nanos) {
                SYSTEM.park(nanos);
                LockSupport.parkNanos(4_000_000);
            }

            @Override
            public void unpark(Thread thread) {
                SYSTEM.unpark(thread);
            }

            @Override
            public long lockOwner(long threadId) {
                return NO_OWNER;
            }
        };
        gate = new PluginGate<>(new GateConfig(0, 1_000_000, 30_000_000, 60_000_000_000L, 60_000_000_000L, 100_000_000L), reports::add, slow);
        assertEquals(0, gate.wakeNanos());
        for (int i = 0; i < 10; i++) {
            wakes("QUEUED", () -> {
                gate.enter("外掛");
                gate.exit();
            }, true, () -> {});
        }
        assertTrue(gate.wakeNanos() > 1_500_000 && gate.wakeNanos() <= 10_000_000, () -> "估計值 " + gate.wakeNanos());
    }

    /** 叫醒一個人要多久，會決定等多久才直接指定下一個人；上下限都要守住。 */
    @Test
    void patienceGrowsWithSlowWakeups() {
        GateConfig config = new GateConfig(0, 1_000_000, 30_000_000, 1, 1, 0);
        assertEquals(1_000_000, config.patience(8, 0));
        assertEquals(1_000_000, config.patience(3, 50_000));
        assertEquals(12_000_000, config.patience(3, 1_000_000));
        assertEquals(30_000_000, config.patience(31, 10_000_000));
        assertEquals(1_000_000, config.withFixedPatience().patience(31, 10_000_000));
    }

    /**
     * 查鎖的間隔比測試時限還長，沒有人叫醒的執行緒會一直睡。少叫醒一次不會出錯，只會讓每次跨區都慢幾毫秒，
     * 其他測試看不出來。
     *
     * <p>有一種寫錯這裡抓不到：睡著前「先公布 parked 再看條件」的順序對調。錯過喚醒的空窗只有幾個指令，從外面沒辦法
     * 停在中間；後果也只是晚到下一次查鎖才醒，不影響正確性。跟過去時把權杖交給鎖的擁有者卻沒有叫醒他也一樣：要先查過
     * 鎖才會走到那裡，查鎖的間隔不能調長，所以分不出是被叫醒還是自己醒來。
     */
    @Test
    void waitersAreWokenByWhoeverLetsThemContinue() throws Exception {
        for (long patience : new long[] {0, 60_000_000_000L}) {
            gate = new PluginGate<>(new GateConfig(0, patience, patience, 60_000_000_000L, 60_000_000_000L, 100_000_000L), reports::add);

            // QUEUED：等別人用完權杖
            wakes("QUEUED", () -> {
                gate.enter("外掛");
                gate.exit();
            }, true, () -> {});
            // BORROWING 等甲停下，甲停在 CLEAN 等乙做完整個單位
            wakes("BORROWING", () -> {
                gate.enter("外掛");
                gate.touchForeign("丙");
                gate.exit();
            }, false, gate::safepoint);
            // 甲做到一半，停在 HELD
            wakes("BORROWING", () -> {
                gate.enter("外掛");
                gate.touchForeign("丙");
                gate.exit();
            }, false, gate::checkOwned);
            // CLAIMING：工作單位開始之前等別人用完權杖
            wakes("CLAIMING", () -> {
                gate.holdToken("外掛");
                gate.safepoint();
            }, true, () -> {});
            wakes("QUEUED", () -> {
                gate.keepToken("外掛");
                gate.safepoint();
            }, true, () -> {});
            // 乙要碰甲的區域
            wakes("BORROWING", () -> {
                gate.enter("外掛");
                gate.touchForeign("甲");
                gate.exit();
            }, false, gate::checkOwned);
            wakes("RESERVING", () -> {
                gate.enterExclusive("外掛");
                gate.exitExclusive();
            }, false, gate::safepoint);
        }
    }

    /** 乙睡著等待 {@code state} 之後，甲才執行 {@code release}。兩邊都要在時限內做完。 */
    private void wakes(String state, Body waiting, boolean holdToken, Body release) throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch asleep = new CountDownLatch(1);
        Task first = start("甲", () -> {
            gate.beginRegion("甲");
            if (holdToken) {
                gate.enter("外掛");
            }
            ready.countDown();
            asleep.await();
            if (holdToken) {
                gate.exit();
            }
            release.run();
            gate.endRegion();
        });
        ready.await();
        Task second = start("乙", () -> {
            gate.beginRegion("乙");
            waiting.run();
            gate.endRegion();
        });
        untilState("乙", state);
        until(() -> second.thread.getState() == Thread.State.TIMED_WAITING);
        asleep.countDown();
        first.join();
        second.join();
        assertFree();
    }

    @Test
    void waitersAreNotStarvedByAThreadThatKeepsReentering() throws Exception {
        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger turns = new AtomicInteger();
        List<Task> greedy = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            greedy.add(start("搶權杖" + i, () -> {
                while (!stop.get()) {
                    gate.enter("貪心");
                    long end = System.nanoTime() + 20_000;
                    while (System.nanoTime() < end) {
                        Thread.onSpinWait();
                    }
                    gate.exit();
                }
            }));
        }
        // 做得完就代表輪得到。不量等了多久：電腦忙的時候，光是沒排到就可能好幾秒
        while (turns.get() < 50) {
            gate.enter("客氣");
            gate.exit();
            turns.incrementAndGet();
            LockSupport.parkNanos(100_000);
        }
        stop.set(true);
        for (Task task : greedy) {
            task.join();
        }
        assertFree();
    }

    // ───── 標示支援的外掛中途要求別的區域 ─────

    private static final long LONG = 60_000_000_000L;
    private static final long SHORT = 50_000_000L;

    @Test
    void twoNativePluginsNeedingEachOthersRegionBothSucceed() throws Exception {
        for (int round = 0; round < 200; round++) {
            CyclicBarrier both = new CyclicBarrier(2);
            AtomicInteger inside = new AtomicInteger();
            AtomicInteger waited = new AtomicInteger();
            List<Task> tasks = new ArrayList<>();
            for (String[] pair : new String[][] {{"甲", "乙"}, {"乙", "甲"}}) {
                tasks.add(start(pair[0], () -> {
                    gate.beginRegion(pair[0]);
                    both.await(); // 兩邊都已經在外掛程式碼裡
                    waited.addAndGet(gate.keepToken("原生" + pair[0], LONG) ? 1 : 0);
                    gate.touchForeign(pair[1]);
                    assertEquals(1, inside.incrementAndGet());
                    assertTrue(gate.mayAccess(pair[1]));
                    assertTrue(gate.mayAccess(pair[0]));
                    Thread.yield();
                    inside.decrementAndGet();
                    gate.safepoint();
                    gate.endRegion();
                }));
            }
            for (Task task : tasks) {
                task.join();
            }
            assertEquals(1, waited.get(), "後取得的一方要知道世界可能變了");
            assertFree();
        }
    }

    @Test
    void nativePluginGivesTheRegionsBackAtTheNextSafepoint() throws Exception {
        gate.beginRegion("甲");
        gate.keepToken("原生", LONG);
        gate.touchForeign("乙");
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            gate.endRegion();
        });
        untilState("乙", "CLEAN");
        assertTrue(gate.isExclusive());
        gate.safepoint();
        other.join();
        assertFalse(gate.hasToken());
        gate.endRegion();
        assertFree();
    }

    @Test
    void nativePluginHoldingALockAnotherRegionNeedsDoesNotHang() throws Exception {
        Object lock = new Object();
        CountDownLatch locked = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            locked.await();
            synchronized (lock) {
                Thread.yield();
            }
            gate.endRegion();
        });
        gate.beginRegion("甲");
        synchronized (lock) {
            locked.countDown();
            until(() -> other.thread.getState() == Thread.State.BLOCKED);
            gate.keepToken("原生", LONG);
            // 對方卡在這把鎖上，正在做的事沒做完，所以它的區域不能碰；別的區域可以
            assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("乙"));
            gate.touchForeign("丙");
        }
        gate.endRegion();
        other.join();
        assertFree();
    }

    @Test
    void nativePluginGivesUpWhenARegionWaitsForItsResult() throws Exception {
        CountDownLatch result = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            running.countDown();
            result.await(); // 協調器看不到這種等待
            gate.endRegion();
        });
        running.await();
        gate.beginRegion("甲");
        gate.keepToken("原生", SHORT);
        assertThrows(CrossRegionConflictException.class, () -> gate.touchForeign("乙"));
        result.countDown();
        other.join();
        gate.endRegion();
        assertFree();
    }

    @Test
    void nativePluginGivesUpWhenTheHolderWaitsForItsResult() throws Exception {
        CountDownLatch result = new CountDownLatch(1);
        CountDownLatch held = new CountDownLatch(1);
        Task holder = start("乙", () -> {
            gate.beginRegion("乙");
            gate.enter("排隊");
            held.countDown();
            result.await();
            gate.touchForeign("甲");
            gate.exit();
            gate.endRegion();
        });
        gate.beginRegion("甲");
        held.await();
        gate.keepToken("原生", SHORT);
        assertFalse(gate.hasToken());
        result.countDown();
        // 放棄之後照常執行；別人取得獨占時，下一次檢查仍然要等
        while (!holder.done.isDone()) {
            gate.checkOwned();
            gate.safepoint();
        }
        holder.join();
        gate.endRegion();
        assertFree();
    }

    @Test
    void queuedPluginInTheSameUnitStillWaitsForTheToken() throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch gaveUp = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        Task holder = start("乙", () -> {
            gate.enter("排隊");
            held.countDown();
            gaveUp.await();
            Thread.sleep(3 * SHORT / 1_000_000);
            finished.set(true);
            gate.exit();
        });
        held.await();
        gate.beginRegion("甲");
        gate.keepToken("原生", SHORT);
        assertFalse(gate.hasToken());
        gaveUp.countDown();
        gate.enter("另一個排隊的");
        assertTrue(finished.get(), "權杖還在別人手上就執行了排隊的外掛");
        assertTrue(gate.hasToken());
        gate.exit();
        gate.endRegion();
        holder.join();
        assertFree();
    }

    /** 拿著權杖的人可能在等這個區域做完很多件事：等不到一次之後，在他放手之前都不再等。 */
    @Test
    void aMissedLimitIsNotWaitedForAgainUntilTheHolderLetsGo() throws Exception {
        List<CountDownLatch> held = List.of(new CountDownLatch(1), new CountDownLatch(1));
        List<CountDownLatch> release = List.of(new CountDownLatch(1), new CountDownLatch(1));
        Task holder = start("乙", () -> {
            for (int i = 0; i < 2; i++) {
                gate.enter("排隊");
                held.get(i).countDown();
                release.get(i).await();
                gate.exit();
            }
        });
        gate.beginRegion("甲");
        held.get(0).await();
        assertTrue(gate.keepToken("原生", SHORT));
        for (int i = 0; i < 1_000; i++) {
            assertFalse(gate.keepToken("原生", SHORT), "還在同一次持有裡");
            assertFalse(gate.holdToken("原生", SHORT), "還在同一次持有裡");
            assertFalse(gate.hasToken());
        }
        release.get(0).countDown();
        held.get(1).await();
        assertTrue(gate.holdToken("原生", SHORT), "已經換成下一次持有");
        assertFalse(gate.keepToken("原生", SHORT));
        release.get(1).countDown();
        holder.join();
        assertFalse(gate.keepToken("原生", SHORT));
        assertTrue(gate.hasToken(), "放手之後就拿得到");
        gate.endRegion();
        assertFree();
    }

    /** 權利是暫時轉來的時候，做完就要等歸還，不可以因為先前等不到而直接往下走。 */
    @Test
    void aMissedLimitDoesNotSkipWaitingForALentRight() throws Exception {
        ReentrantLock lock = new ReentrantLock();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Task holder = start("丙", () -> {
            gate.enter("排隊");
            held.countDown();
            release.await();
            gate.exit();
        });
        gate.beginRegion("甲");
        held.await();
        assertTrue(gate.keepToken("原生", SHORT));
        release.countDown();
        holder.join();
        gate.keepToken("原生", SHORT);
        assertTrue(gate.hasToken());
        CountDownLatch locked = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        Task other = start("乙", () -> {
            gate.beginRegion("乙");
            lock.lock();
            locked.countDown();
            gate.enter("乙外掛"); // 甲卡在這把鎖上，權利先轉過來
            lock.unlock();
            Thread.sleep(3 * SHORT / 1_000_000);
            finished.set(true);
            gate.exit();
            gate.endRegion();
        });
        locked.await();
        untilState("乙", "QUEUED");
        lock.lock();
        lock.unlock();
        gate.keepToken("原生", SHORT);
        assertTrue(finished.get(), "權利還在別人手上就往下走了");
        assertTrue(gate.hasToken());
        other.join();
        gate.endRegion();
        assertFree();
    }

    @Test
    void theLimitOnlyLastsForOneUnit() throws Exception {
        gate.beginRegion("甲");
        gate.keepToken("原生", SHORT);
        gate.safepoint();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch held = new CountDownLatch(1);
        Task holder = start("乙", () -> {
            gate.enter("排隊");
            held.countDown();
            release.await();
            gate.exit();
        });
        held.await();
        Task late = start("放手", () -> {
            Thread.sleep(3 * SHORT / 1_000_000);
            release.countDown();
        });
        gate.keepToken("動作");
        assertTrue(gate.hasToken());
        late.join();
        holder.join();
        gate.endRegion();
        assertFree();
    }
}
