package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lightcone.command.DeferredRuns;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 玩家的操作途中觸發資料包函式，同時別的外掛會跨區拿走物品、把玩家移到別的區域，玩家也會離線與重新加入。
 * 規則和 {@code Functions.run}、{@code Functions.runDeferred} 相同，用真正的協調器執行。
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CommandLeaveTest {

    private static final int REGIONS = 4;
    private static final int PLAYERS = 12;
    private static final int ITEMS = 1000;

    /** 沒有同步：協調器正確時，任何時候都只有一條執行緒會存取。 */
    private static final class Player {
        int region;
        int items = ITEMS;
        int saved;
        boolean online = true;
    }

    private final PluginGate<Object> gate = new PluginGate<>(GateConfig.DEFAULT, text -> {});
    private final DeferredRuns deferred = new DeferredRuns();
    private final Player[] players = new Player[PLAYERS];
    private final ConcurrentLinkedQueue<String> problems = new ConcurrentLinkedQueue<>();
    private final AtomicInteger direct = new AtomicInteger();
    private final AtomicInteger later = new AtomicInteger();
    private final AtomicInteger left = new AtomicInteger();
    /** 只在持有獨占時存取。 */
    private int ground;
    private Runnable afterRead = () -> {};

    @Test
    void 觸發的函式不會讓呼叫者的狀態過期也不會遇到離線的玩家() throws Exception {
        this.simulate();
        assertTrue(this.problems.isEmpty(), () -> this.problems.size() + " 個問題，第一個：" + this.problems.peek());
        assertEquals(PLAYERS * ITEMS, this.total());
        assertTrue(this.direct.get() > 100 && this.later.get() > 100 && this.left.get() > 100,
            () -> "當場 " + this.direct + "、延後 " + this.later + "、離線 " + this.left);
    }

    /** 對照：操作途中等待權杖就會出錯，代表測試分得出來。 */
    @Test
    void 操作途中等待就會用到過期的狀態() throws Exception {
        this.interleave(false);
        assertEquals(List.of("操作途中狀態被別人改掉"), List.copyOf(this.problems));
    }

    @Test
    void 函式延後執行時操作途中的狀態不會過期() throws Exception {
        this.interleave(true);
        assertEquals(List.of(), List.copyOf(this.problems));
        assertEquals(1, this.later.get());
        assertEquals(ITEMS - 2, this.players[0].items); // 外掛拿走一個，函式拿走一個
        assertEquals(2, this.ground);
    }

    /**
     * 不靠時機：玩家的操作讀完數量之前，別的外掛已經持有權杖；讀完之後，外掛才存取他的區域，而且一定會等到他的執行緒
     * 停下來。停在觸發函式的地方，就是操作途中；停在操作結束後的安全點，就沒有問題。
     */
    private void interleave(final boolean defer) throws Exception {
        final Player player = this.players[0] = new Player();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch read = new CountDownLatch(1);
        this.afterRead = read::countDown;
        this.join(List.of(
            this.start("玩家的區域", () -> {
                this.await(entered);
                this.gate.beginRegion(0);
                this.act(player, defer);
                this.runDeferred();
                this.gate.endRegion();
            }),
            this.start("外掛的區域", () -> {
                this.gate.beginRegion(1);
                this.gate.enter("外掛");
                entered.countDown();
                this.await(read);
                this.gate.touchForeign(0);
                --player.items;
                ++this.ground;
                this.gate.exit();
                this.gate.endRegion();
            })));
    }

    private void await(final CountDownLatch latch) {
        try {
            if (!latch.await(30L, TimeUnit.SECONDS)) {
                this.problems.add("另一條執行緒沒有前進");
            }
        } catch (final InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private int total() {
        int total = this.ground;
        for (final Player player : this.players) {
            total += player.online ? player.items : player.saved;
        }
        return total;
    }

    private void simulate() throws Exception {
        for (int i = 0; i < PLAYERS; ++i) {
            this.players[i] = new Player();
            this.players[i].region = i % REGIONS;
        }
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < REGIONS; ++i) {
            final int region = i;
            threads.add(this.start("區域 " + i, () -> this.region(region)));
        }
        this.join(threads);
    }

    private Thread start(final String name, final Runnable body) {
        final Thread thread = new Thread(() -> {
            try {
                body.run();
            } catch (final Throwable ex) {
                this.problems.add(ex.toString());
            }
        }, name);
        thread.start();
        return thread;
    }

    private void join(final List<Thread> threads) throws InterruptedException {
        for (final Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(100));
            assertTrue(!thread.isAlive(), this.gate::dump);
        }
    }

    private void region(final int region) {
        final Random random = new Random(region);
        for (int tick = 0; tick < 400; ++tick) {
            this.gate.beginRegion(region);
            for (final Player player : this.players) {
                if (player.region == region) {
                    switch (random.nextInt(8)) {
                        case 0 -> this.leaveOrJoin(player);
                        case 1, 2 -> this.plugin(region, random);
                        case 3 -> {
                            this.gate.keepToken("封包"); // 先取得權杖的操作
                            if (player.region == region) {
                                this.act(player, true);
                            }
                        }
                        default -> this.act(player, true);
                    }
                    this.runDeferred();
                    this.gate.safepoint();
                }
            }
            this.gate.endRegion();
        }
    }

    /** 先讀數量，觸發函式，再寫回；和把物品疊用掉一個的操作相同。 */
    private void act(final Player player, final boolean defer) {
        if (!player.online) {
            return;
        }
        final int items = player.items;
        final int region = player.region;
        final int[] taken = {0};
        this.afterRead.run();
        this.trigger(player, defer, taken);
        if (player.items != items - taken[0] || player.region != region || !player.online) {
            this.problems.add("操作途中狀態被別人改掉");
        }
        player.items = items - taken[0];
    }

    private void trigger(final Player player, final boolean defer, final int[] taken) {
        final Runnable function = () -> {
            if (!player.online) {
                this.problems.add("函式執行時玩家已經離線");
            }
            --player.items;
            ++this.ground;
            ++taken[0];
        };
        if (defer) {
            try {
                this.gate.touchGlobal();
            } catch (final CrossRegionConflictException | IllegalStateException ex) {
                this.later.incrementAndGet();
                this.deferred.add(function);
                return;
            }
        }
        this.gate.enter("函式");
        try {
            this.gate.touchGlobal();
            this.direct.incrementAndGet();
            function.run();
        } finally {
            this.gate.exit();
        }
    }

    private void runDeferred() {
        if (!this.deferred.isPending()) {
            return;
        }
        this.gate.enterExclusive("函式");
        try {
            this.gate.touchGlobal();
            for (Runnable run; (run = this.deferred.poll()) != null; ) {
                run.run();
            }
        } finally {
            this.gate.exitExclusive();
        }
    }

    /** 離線：存檔之後還要通知外掛，全部做完才算離線。 */
    private void leaveOrJoin(final Player player) {
        final int region = player.region;
        this.gate.holdToken("離線");
        if (player.region != region) {
            return;
        }
        if (player.online) {
            player.saved = player.items;
            this.event();
            player.online = false;
            this.left.incrementAndGet();
        } else {
            player.items = player.saved;
            this.event();
            player.online = true;
        }
    }

    private void event() {
        this.gate.enter("監聽者");
        Thread.onSpinWait();
        this.gate.exit();
    }

    /** 別的外掛跨區拿走物品，或把玩家移到自己的區域。 */
    private void plugin(final int region, final Random random) {
        final Player target = this.players[random.nextInt(PLAYERS)];
        this.gate.enter("外掛");
        try {
            this.gate.touchGlobal();
            this.gate.touchForeign(target.region);
            if (target.online) {
                if (random.nextBoolean()) {
                    --target.items;
                    ++this.ground;
                } else {
                    target.region = region;
                }
            }
        } catch (final CrossRegionConflictException ex) {
            this.problems.add(ex.getMessage());
        } finally {
            this.gate.exit();
        }
    }
}
