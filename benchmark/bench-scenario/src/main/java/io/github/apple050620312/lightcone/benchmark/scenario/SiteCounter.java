package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.List;

/**
 * 一個地點所有裝置的計數。
 *
 * <p>由裝置所在的 region 每 tick 更新，由外掛自己的執行緒讀取。region 合併或分割後執行緒會換，
 * 但計數放在這裡，不會歸零。所有方法都同步，讀到的一定是同一個時間點的完整狀態。
 */
public final class SiteCounter {

    public record Reading(String rigId, String kind, long ticks, long count, int periodTicks) {}

    private final RigPlan plan;
    private final boolean[] powered;
    private final long[] counts;
    private final long[] lastChange;
    private long ticks;
    private boolean sampled;

    private long startT = Long.MAX_VALUE;
    private long endT = Long.MAX_VALUE;
    private long[] startCounts;
    private long startTicks;
    private long[] endCounts;
    private long endTicks;

    SiteCounter(final RigPlan plan) {
        this.plan = plan;
        this.powered = new boolean[plan.clocks().size()];
        this.counts = new long[plan.size()];
        this.lastChange = new long[plan.size()];
    }

    public RigPlan plan() {
        return this.plan;
    }

    /** @param outputs 每個時鐘輸出點目前有沒有訊號；區塊沒有載入時為 {@code null} */
    public synchronized void tick(final long t, final boolean[] outputs) {
        ++this.ticks;
        if (outputs != null) {
            for (int i = 0; i < outputs.length; ++i) {
                if (this.sampled && outputs[i] && !this.powered[i]) {
                    this.add(i, 1);
                }
                this.powered[i] = outputs[i];
            }
            this.sampled = true;
        }
        if (this.startCounts == null && t >= this.startT) {
            this.startCounts = this.counts.clone();
            this.startTicks = this.ticks;
        }
        if (this.startCounts != null && this.endCounts == null && t >= this.endT) {
            this.endCounts = this.counts.clone();
            this.endTicks = this.ticks;
        }
    }

    public synchronized void hopperMoved(final int hopperIndex, final int amount) {
        this.add(this.plan.clocks().size() + hopperIndex, amount);
    }

    private void add(final int index, final int amount) {
        this.counts[index] += amount;
        this.lastChange[index] = this.ticks;
    }

    synchronized void arm(final long startT, final long endT) {
        this.startT = startT;
        this.endT = endT;
        this.startCounts = null;
        this.endCounts = null;
    }

    synchronized boolean closed() {
        return this.endCounts != null;
    }

    /** 量測時段內的結果。region 停住、等不到量測時段結束的 tick 時，以目前的計數為準。 */
    synchronized List<Reading> readings() {
        final long[] end = this.endCounts != null ? this.endCounts : this.counts;
        final long[] start = this.startCounts != null ? this.startCounts : end;
        final long elapsed = this.startCounts == null ? 0L : (this.endCounts != null ? this.endTicks : this.ticks) - this.startTicks;
        final List<Reading> out = new ArrayList<>();
        for (int i = 0; i < end.length; ++i) {
            final boolean clock = i < this.plan.clocks().size();
            final int hopper = i - this.plan.clocks().size();
            out.add(new Reading(
                clock ? this.plan.clocks().get(i).rigId() : this.plan.hoppers().get(hopper).rigId(),
                clock ? "clock" : "hopper", elapsed, end[i] - start[i], this.period(i)));
        }
        return out;
    }

    /** 最近兩個週期內有動作的裝置數。 */
    synchronized int running() {
        int out = 0;
        for (int i = 0; i < this.counts.length; ++i) {
            if (this.counts[i] > 0 && this.ticks - this.lastChange[i] <= 2L * this.period(i)) {
                ++out;
            }
        }
        return out;
    }

    private int period(final int index) {
        final int clocks = this.plan.clocks().size();
        return index < clocks ? this.plan.clocks().get(index).periodTicks() : this.plan.hoppers().get(index - clocks).periodTicks();
    }
}
