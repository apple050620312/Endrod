package lightcone.plugin;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;

/**
 * 伺服器自動更新分數的計分板。每位玩家每個 tick 都會走訪好幾次，所以走訪時不上鎖；加入計分板時整份換掉。
 * 只以弱參照保留，外掛不再使用的計分板可以回收。
 */
public final class TrackedBoards {

    private volatile List<WeakReference<Scoreboard>> boards = List.of();

    public synchronized void add(final Scoreboard board) {
        final List<WeakReference<Scoreboard>> next = new ArrayList<>(this.boards.size() + 1);
        for (final WeakReference<Scoreboard> reference : this.boards) {
            final Scoreboard tracked = reference.get();
            if (tracked == board) {
                return; // 兩個區域可能同時為同一個計分板登記，重複的話分數會算兩次
            }
            if (tracked != null) {
                next.add(reference);
            }
        }
        next.add(new WeakReference<>(board));
        this.boards = List.copyOf(next);
    }

    public void forAllObjectives(final ObjectiveCriteria criteria, final ScoreHolder holder, final Consumer<ScoreAccess> operation) {
        final List<WeakReference<Scoreboard>> boards = this.boards;
        if (!PluginTiers.isActive()) {
            each(boards, criteria, holder, operation);
            return;
        }
        for (final WeakReference<Scoreboard> reference : boards) {
            final Scoreboard board = reference.get();
            if (board != null && board.lightcone$tracks(criteria)) {
                // 拿著鎖等獨占的話，等這把鎖的區域永遠停不下來
                RegionAccess.claimShared();
                synchronized (this) {
                    each(this.boards, criteria, holder, operation); // 等待期間可能新增過
                }
                return;
            }
        }
    }

    private static void each(
        final List<WeakReference<Scoreboard>> boards, final ObjectiveCriteria criteria, final ScoreHolder holder, final Consumer<ScoreAccess> operation
    ) {
        for (int i = 0, len = boards.size(); i < len; ++i) {
            final Scoreboard board = boards.get(i).get();
            if (board != null) {
                board.forAllObjectives(criteria, holder, operation);
            }
        }
    }
}
