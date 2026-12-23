package io.github.apple050620312.lightcone.benchmark.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class SiteCounterTest {

    private final SiteCounter counter = new SiteCounter(RigPlan.create(
        new Scenario.Rigs(1, 20, 1, 8, "minecraft:iron_ingot", 128, 3, 16), "siteA", 0, (pos, data) -> { }));
    private int tick;

    private void run(final int ticks, final long fromT, final int msPerTick, final boolean working) {
        for (int i = 0; i < ticks; ++i, ++this.tick) {
            this.counter.tick(fromT + (long) i * msPerTick, new boolean[] {working && this.tick % 20 < 10});
            if (working && this.tick % 8 == 0) {
                this.counter.hopperMoved(0, 1);
            }
        }
    }

    @Test
    void countsOnlyInsideTheWindow() {
        this.run(100, 0, 50, true);
        this.counter.arm(6000, 11000);
        this.run(200, 5000, 50, true);
        assertTrue(this.counter.closed());
        final List<SiteCounter.Reading> r = this.counter.readings();
        assertEquals(new SiteCounter.Reading("clock-siteA-00", "clock", 100, 5, 20), r.get(0));
        assertEquals(100, r.get(1).ticks());
        assertEquals(12.5, r.get(1).count(), 0.5);
        assertEquals(2, this.counter.running());
    }

    @Test
    void slowRegionKeepsTheRatioButStoppedDeviceDoesNot() {
        this.counter.arm(0, 20_000);
        this.run(101, 0, 200, true);
        assertEquals(new SiteCounter.Reading("clock-siteA-00", "clock", 100, 5, 20), this.counter.readings().get(0));
        this.counter.arm(100_000, 105_000);
        this.run(101, 100_000, 50, false);
        assertEquals(100, this.counter.readings().get(0).ticks());
        assertEquals(0, this.counter.readings().get(0).count());
        assertEquals(0, this.counter.running());
    }

    @Test
    void frozenRegionReportsWhatWasSeen() {
        this.counter.arm(1000, 6000);
        assertEquals(0, this.counter.readings().get(0).ticks());
        this.run(40, 1000, 50, true);
        assertFalse(this.counter.closed());
        assertEquals(39, this.counter.readings().get(0).ticks());
    }

    @Test
    void churnFollowsTheClock() {
        final Scenario s8 = Fixtures.scenario("S8", 0);
        final List<ChurnSchedule.Entry> all = ChurnSchedule.create(s8.churn(), s8.drop(), 1000, 1_801_000);
        assertEquals(20, all.stream().filter(e -> e.action() == ChurnSchedule.Action.BRIDGE).count());
        assertEquals(19, all.stream().filter(e -> e.action() == ChurnSchedule.Action.APART).count());
        assertEquals(179, all.stream().filter(e -> e.action() == ChurnSchedule.Action.DROP).count());
        assertEquals(new ChurnSchedule.Entry(61_000, ChurnSchedule.Action.BRIDGE), all.get(5));
        assertTrue(all.stream().allMatch(e -> e.t() > 1000 && e.t() < 1_801_000));
    }
}
