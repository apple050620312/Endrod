package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** S8 在量測窗口內的動作時間表。 */
final class ChurnSchedule {

    enum Action { APART, BRIDGE, DROP }

    record Entry(long t, Action action) {}

    private ChurnSchedule() {}

    static List<Entry> create(final Scenario.Churn churn, final Scenario.ItemDrop drop, final long startT, final long endT) {
        final List<Entry> out = new ArrayList<>();
        final long apart = churn.apartSeconds() * 1000L;
        final long cycle = apart + churn.bridgeSeconds() * 1000L;
        for (long t = startT; t < endT; t += cycle) {
            // 第一段分開階段，玩家本來就在位置上
            if (t > startT) {
                out.add(new Entry(t, Action.APART));
            }
            if (t + apart < endT) {
                out.add(new Entry(t + apart, Action.BRIDGE));
            }
        }
        final long every = drop.everySeconds() * 1000L;
        for (long t = startT + every; t < endT; t += every) {
            out.add(new Entry(t, Action.DROP));
        }
        out.sort(Comparator.comparingLong(Entry::t).thenComparing(Entry::action));
        return out;
    }
}
