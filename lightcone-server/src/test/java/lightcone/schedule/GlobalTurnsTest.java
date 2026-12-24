package lightcone.schedule;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

class GlobalTurnsTest {

    private static final long MILLIS = 1_000_000L;

    private final GlobalTurns turns = new GlobalTurns();

    private GlobalTurns.Turn region(final long since) {
        return this.turns.add(since * MILLIS);
    }

    private boolean yields(final long at) {
        return this.turns.mustYield(at * MILLIS);
    }

    @Test
    void 每個區域都走完一個tick才輪到全域() {
        final GlobalTurns.Turn a = this.region(0);
        final GlobalTurns.Turn b = this.region(0);
        a.finished(700 * MILLIS);
        b.finished(740 * MILLIS);
        this.turns.stopped(250 * MILLIS, 1_000 * MILLIS);
        assertTrue(this.yields(1_000));
        a.finished(1_010 * MILLIS);
        assertTrue(this.yields(1_011));
        a.finished(1_060 * MILLIS);
        assertTrue(this.yields(1_061)); // 同一個區域走兩次不算
        b.finished(1_070 * MILLIS);
        assertFalse(this.yields(1_071));
        assertFalse(this.yields(1_072));
    }

    @Test
    void 停住時做到一半的tick不算() {
        final GlobalTurns.Turn a = this.region(0);
        this.turns.stopped(250 * MILLIS, 1_000 * MILLIS);
        a.finished(740 * MILLIS); // 停住之前開始，1,000 之後才收尾
        assertTrue(this.yields(1_010));
        a.finished(1_010 * MILLIS);
        assertFalse(this.yields(1_015));
        // 剛好在恢復的那一刻開始的算
        this.turns.stopped(250 * MILLIS, 2_000 * MILLIS);
        a.finished(2_000 * MILLIS);
        assertFalse(this.yields(2_001));
    }

    @Test
    void 做到一半就卡住的區域到時間後放行() {
        for (final long stopped : new long[] {40L, 250L, 5_000L}) {
            final GlobalTurnsTest test = new GlobalTurnsTest();
            final GlobalTurns.Turn a = test.region(0);
            final long limit = Math.min(stopped, 1_000L);
            test.turns.stopped(stopped * MILLIS, 10_000 * MILLIS);
            a.finished(9_000 * MILLIS);
            assertTrue(test.yields(10_000 + limit - 1));
            assertFalse(test.yields(10_000 + limit));
            // 放行之後不再擋，直到下一次停住
            assertFalse(test.yields(10_000 + limit + 1));
            test.turns.stopped(stopped * MILLIS, 20_000 * MILLIS);
            assertTrue(test.yields(20_001));
        }
    }

    @Test
    void 之後才出現的區域不必等() {
        final GlobalTurns.Turn old = this.region(0);
        this.turns.stopped(250 * MILLIS, 1_000 * MILLIS);
        this.region(1_005);
        assertTrue(this.yields(1_010));
        old.finished(1_020 * MILLIS);
        assertFalse(this.yields(1_021));
        // 下一次就和其他區域一樣
        this.turns.stopped(250 * MILLIS, 2_000 * MILLIS);
        old.finished(2_010 * MILLIS);
        assertTrue(this.yields(2_011));
    }

    @Test
    void 合併或移除的區域不必等() {
        final GlobalTurns.Turn a = this.region(0);
        final GlobalTurns.Turn b = this.region(0);
        this.turns.stopped(250 * MILLIS, 1_000 * MILLIS);
        a.finished(1_010 * MILLIS);
        assertTrue(this.yields(1_011));
        b.remove();
        assertFalse(this.yields(1_012));
        // 分割時原本的移除，產生的是新的
        this.turns.stopped(250 * MILLIS, 2_000 * MILLIS);
        a.remove();
        this.region(2_005);
        this.region(2_005);
        assertFalse(this.yields(2_006));
    }

    @Test
    void 卡住的區域最多擋住一秒() {
        this.region(0);
        this.turns.stopped(5_000 * MILLIS, 10_000 * MILLIS);
        assertTrue(this.yields(10_999));
        assertFalse(this.yields(11_000));
    }

    @Test
    void 讓出的時間不會比停住的久() {
        this.region(0);
        this.turns.stopped(40 * MILLIS, 1_000 * MILLIS);
        assertTrue(this.yields(1_039));
        assertFalse(this.yields(1_040));
        this.turns.stopped(3 * MILLIS, 2_000 * MILLIS);
        assertFalse(this.yields(2_030)); // 平常到下一個 tick 早就過了
    }

    @Test
    void 沒有停住區域時不必等() {
        this.region(0);
        assertFalse(this.yields(0));
        this.turns.stopped(0L, 0L);
        assertFalse(this.yields(1));
    }

    @Test
    void 時鐘是負數或溢位時也一樣() {
        final long start = Long.MAX_VALUE - 5L * MILLIS;
        final GlobalTurns.Turn a = this.turns.add(start - 100L * MILLIS);
        this.turns.stopped(250L * MILLIS, start);
        assertTrue(this.turns.mustYield(start + 10L * MILLIS));
        a.finished(start + 20L * MILLIS);
        assertFalse(this.turns.mustYield(start + 21L * MILLIS));
    }

    /** 排程器裡的一項：最早到期的先做。 */
    private static final class Item {
        final GlobalTurns.Turn turn;
        final long cost;
        long due;
        int ticks;
        long lastEnd;
        long longest;

        Item(final GlobalTurns.Turn turn, final long cost) {
            this.turn = turn;
            this.cost = cost;
        }
    }

    /**
     * 只有一條執行緒的假排程器，全域 tick 每次停住所有人 {@code work} 毫秒。
     *
     * @return 走了幾毫秒
     */
    private long simulate(final Item global, final List<Item> regions, final long work, final int globalTicks) {
        long now = 0L;
        final List<Item> all = new ArrayList<>(regions);
        all.add(global);
        while (global.ticks < globalTicks) {
            final Item next = all.stream().min(Comparator.comparingLong(item -> item.due)).orElseThrow();
            now = Math.max(now, next.due);
            final long start = now;
            if (next == global) {
                if (this.turns.mustYield(now)) {
                    next.due = now + GlobalTurns.RETRY_NANOS;
                    continue;
                }
                now += work * MILLIS;
                this.turns.stopped(work * MILLIS, now);
            } else {
                now += next.cost;
                next.turn.finished(start);
                next.longest = Math.max(next.longest, now - next.lastEnd);
                next.lastEnd = now;
            }
            next.ticks++;
            next.due = Math.max(now, start + 50L * MILLIS);
        }
        return now / MILLIS;
    }

    @Test
    void 只有一條執行緒時每個區域都會前進() {
        for (final int count : new int[] {1, 2, 40}) {
            for (final long work : new long[] {5L, 40L, 100L, 250L}) {
                final GlobalTurnsTest test = new GlobalTurnsTest();
                final List<Item> regions = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    regions.add(new Item(test.region(0), MILLIS));
                }
                final long took = test.simulate(new Item(null, 0L), regions, work, 200);
                final String what = count + " 個區域，每 tick " + work + " ms：" + took + " ms " + Arrays.toString(regions.stream().mapToInt(region -> region.ticks).toArray());
                // 工作做得完時全域 tick 不變慢，做不完時每個區域每輪都前進一次
                assertTrue(took <= 200L * Math.max(50L, work + count + 2L) + 50L, what);
                for (final Item region : regions) {
                    assertTrue(region.ticks >= 198, what);
                    assertTrue(region.longest <= (work + 50L + 2L * count) * MILLIS, what + "，最長 " + region.longest / MILLIS);
                }
            }
        }
    }

    @Test
    void 有一個區域一直走不完時全域仍會前進() {
        this.region(0);
        final Item region = new Item(this.region(0), MILLIS);
        final long took = this.simulate(new Item(null, 0L), List.of(region), 100L, 100);
        assertTrue(took <= 100L * 202L, took + " ms");
        assertTrue(region.ticks >= 150);
    }
}
