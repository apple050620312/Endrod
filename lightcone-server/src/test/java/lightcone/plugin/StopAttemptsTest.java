package lightcone.plugin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StopAttemptsTest {

    private final PluginGate<Object> gate = new PluginGate<>(GateConfig.DEFAULT, text -> {});
    private final AtomicBoolean done = new AtomicBoolean();
    /** 旁邊的區域兩件事之間最久隔了多久。 */
    private final AtomicLong longest = new AtomicLong();

    /** 一直有小事要做的區域。 */
    private Thread neighbour() {
        return Thread.ofPlatform().daemon().start(() -> {
            long last = System.nanoTime();
            while (!this.done.get()) {
                this.gate.beginRegion("旁邊");
                for (int i = 0; i < 20; i++) {
                    final long now = System.nanoTime();
                    this.longest.accumulateAndGet(now - last, Math::max);
                    last = now;
                    LockSupport.parkNanos(100_000L);
                    this.gate.safepoint();
                }
                this.gate.endRegion();
            }
        });
    }

    /** 做到一半的區域，{@code release} 之後才做完。 */
    private Thread busy(final CountDownLatch started, final CountDownLatch release) {
        return Thread.ofPlatform().daemon().start(() -> {
            this.gate.beginRegion("忙碌");
            started.countDown();
            try {
                release.await();
            } catch (final InterruptedException ex) {
                return;
            }
            this.gate.endRegion();
        });
    }

    private long measure(final LongSupplier work) {
        final Thread neighbour = this.neighbour();
        try {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50L));
            this.longest.set(0L);
            this.gate.beginRegion("呼叫者");
            final long took = work.getAsLong();
            this.gate.endRegion();
            return took;
        } finally {
            this.done.set(true);
            LockSupport.unpark(neighbour);
        }
    }

    @Test
    void 有區域很忙時其他區域不必陪著停() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread busy = this.busy(started, release);
        started.await();
        final long millis = 1500L;
        CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS).execute(release::countDown);
        final long took = this.measure(() -> {
            final long start = System.nanoTime();
            assertTrue(new StopAttempts(null).reserve(this.gate, "指令", false));
            this.gate.enterExclusive("指令");
            final long ret = System.nanoTime() - start;
            assertTrue(this.gate.isExclusive());
            this.gate.exitExclusive();
            return ret;
        });
        busy.join();
        assertTrue(took >= TimeUnit.MILLISECONDS.toNanos(millis - 200L), () -> "忙碌的區域還沒做完就停住了：" + took);
        // 直接停住的話會是 1500 毫秒；測試的電腦很忙時每一步都可能多等一下
        assertTrue(this.longest.get() < TimeUnit.MILLISECONDS.toNanos(millis / 3L), () -> "旁邊的區域停了 " + this.longest.get() / 1_000_000L + " 毫秒");
    }

    @Test
    void 大家都停得住時馬上取得() {
        this.measure(() -> {
            assertTrue(new StopAttempts(new StopPatience(thread -> null)).reserve(this.gate, "指令", false));
            assertTrue(this.gate.isExclusive());
            this.gate.enterExclusive("指令");
            this.gate.exitExclusive();
            return 0L;
        });
    }

    @Test
    void 外掛自己在等時放棄而且沒有讓大家陪著停() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread busy = this.busy(started, release);
        started.await();
        final long took = this.measure(() -> {
            final StopAttempts attempts = new StopAttempts(new StopPatience(thread -> "Example"));
            final long start = System.nanoTime();
            assertFalse(attempts.reserve(this.gate, "指令", false));
            assertFalse(this.gate.hasToken());
            assertInstanceOf(StuckRegionsException.class, attempts.failure("指令"));
            return System.nanoTime() - start;
        });
        release.countDown();
        busy.join();
        assertTrue(took >= StopPatience.GRACE_NANOS);
        assertTrue(took < StopPatience.LIMIT_NANOS / 2L, () -> "等了 " + took / 1_000_000L + " 毫秒才放棄");
        assertTrue(this.longest.get() < StopPatience.GRACE_NANOS / 2L, () -> "旁邊的區域停了 " + this.longest.get() / 1_000_000L + " 毫秒");
    }

    @Test
    void 已經有權利時不放掉大家() {
        this.gate.beginRegion("呼叫者");
        assertTrue(new StopAttempts(null).reserve(this.gate, "指令", true));
        assertFalse(this.gate.hasToken(), "沒有上限時由之後的呼叫直接停住");
        assertTrue(new StopAttempts(new StopPatience(thread -> null)).reserve(this.gate, "指令", true));
        assertTrue(this.gate.isExclusive());
        this.gate.endRegion();
    }

    /** 呼叫者自己也不等：停不住就回來做別的事，忙碌的區域做完之後再試就成功。 */
    @Test
    void 只試一下就回來() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread busy = this.busy(started, release);
        started.await();
        final StopAttempts attempts = StopAttempts.brief();
        final long took = this.measure(() -> {
            long longest = 0L;
            for (int i = 0; i < 20; i++) {
                final long start = System.nanoTime();
                assertFalse(attempts.reserve(this.gate, "指令", false));
                longest = Math.max(longest, System.nanoTime() - start);
                assertFalse(this.gate.hasToken());
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5L));
                this.gate.safepoint();
            }
            assertInstanceOf(CrossRegionConflictException.class, attempts.failure("指令"));
            release.countDown();
            try {
                busy.join();
            } catch (final InterruptedException ex) {
                throw new AssertionError(ex);
            }
            assertTrue(attempts.reserve(this.gate, "指令", false));
            assertTrue(this.gate.isExclusive());
            this.gate.enterExclusive("指令");
            this.gate.exitExclusive();
            return longest;
        });
        assertTrue(took < TimeUnit.MILLISECONDS.toNanos(300L), () -> "一次就等了 " + took / 1_000_000L + " 毫秒");
        assertTrue(this.longest.get() < TimeUnit.MILLISECONDS.toNanos(300L), () -> "旁邊的區域停了 " + this.longest.get() / 1_000_000L + " 毫秒");
    }

    /** 上次沒停下來的區域還在做同一件事時，再試也不會讓大家又停一次。 */
    @Test
    void 忙碌的區域還沒做完時不再要求大家停() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread busy = this.busy(started, release);
        started.await();
        this.gate.beginRegion("呼叫者");
        final StopAttempts attempts = StopAttempts.brief();
        assertFalse(attempts.reserve(this.gate, "指令", false));
        final long start = System.nanoTime();
        assertFalse(attempts.reserve(this.gate, "指令", false));
        assertTrue(System.nanoTime() - start < StopAttempts.FIRST_NANOS / 2L);
        release.countDown();
        busy.join();
        this.gate.endRegion();
    }

    @Test
    void 關閉伺服器後不再一直試() {
        this.gate.close();
        this.gate.beginRegion("呼叫者");
        final long start = System.nanoTime();
        assertTrue(new StopAttempts(null).reserve(this.gate, "指令", false));
        assertTrue(System.nanoTime() - start < StopAttempts.LIMIT_NANOS / 2L);
        assertEquals(false, this.gate.hasToken());
        this.gate.endRegion();
    }
}
