package lightcone.entity;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.util.AbstractSet;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.jspecify.annotations.Nullable;

/**
 * 一隻生物的行為清單，照加入的順序。
 *
 * <p>核心一邊走訪一邊執行行為，行為可能觸發事件而等待外掛權杖，這段時間別的外掛可以增減同一隻生物的行為。走訪途中改變內容時，
 * 還沒輪到的行為被移除就跳過，加在後面的照樣輪到，不會丟出例外。外掛會直接操作這個集合，所以增減都要支援。
 */
public final class GoalList extends AbstractSet<WrappedGoal> {

    private static final WrappedGoal[] EMPTY = {};

    /** 內容改變時換成新的陣列，走訪的人靠這一點得知清單改過。 */
    private WrappedGoal[] goals = EMPTY;
    /** 裡面有排隊外掛的行為。絕大多數生物沒有，不必每個 tick 都走訪一次。 */
    private boolean fromPlugins;
    /** 裡面有外掛類別的行為，不論等級。 */
    private boolean foreign;

    /** 這一項還在不在清單裡。{@link #contains} 把包著同一個行為的兩項視為相同，拿掉之後又放回時分不出來。 */
    public static boolean holds(final Set<WrappedGoal> goals, final WrappedGoal goal) {
        for (final WrappedGoal present : goals) {
            if (present == goal) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param runningOnly 只看正在執行、而且每個 tick 都要更新的行為
     * @return 第一個排隊的外掛；沒有時是 {@code null}
     */
    public static @Nullable PluginMeta plugin(final Set<WrappedGoal> goals, final boolean runningOnly) {
        if (goals instanceof final GoalList list && !list.fromPlugins) {
            return null;
        }
        for (final WrappedGoal goal : goals) {
            final PluginMeta plugin = goal.lightcone$plugin();
            if (plugin != null && (!runningOnly || goal.isRunning() && goal.requiresUpdateEveryTick())) {
                return plugin;
            }
        }
        return null;
    }

    /**
     * @param runningOnly 只看正在執行、而且每個 tick 都要更新的行為
     * @return 第一個試過存取別的區域的行為屬於哪個標示支援的外掛；沒有時是 {@code null}
     */
    public static @Nullable String borrower(final Set<WrappedGoal> goals, final boolean runningOnly) {
        if (goals instanceof final GoalList list && !list.foreign) {
            return null;
        }
        for (final WrappedGoal goal : goals) {
            final String plugin = goal.lightcone$borrower();
            if (plugin != null && (!runningOnly || goal.isRunning() && goal.requiresUpdateEveryTick())) {
                return plugin;
            }
        }
        return null;
    }

    private static int indexOf(final WrappedGoal[] goals, final WrappedGoal goal) {
        for (int i = 0; i < goals.length; ++i) {
            if (goals[i] == goal) {
                return i;
            }
        }
        return -1;
    }

    private void removeAt(final int index) {
        final WrappedGoal[] after = new WrappedGoal[this.goals.length - 1];
        System.arraycopy(this.goals, 0, after, 0, index);
        System.arraycopy(this.goals, index + 1, after, index, after.length - index);
        this.goals = after;
        this.fromPlugins = false;
        this.foreign = false;
        for (final WrappedGoal goal : after) {
            this.fromPlugins |= goal.lightcone$plugin() != null;
            this.foreign |= goal.lightcone$isForeign();
        }
    }

    @Override
    public boolean add(final WrappedGoal goal) {
        if (this.contains(goal)) {
            return false;
        }
        final WrappedGoal[] after = Arrays.copyOf(this.goals, this.goals.length + 1);
        after[after.length - 1] = goal;
        this.goals = after;
        this.fromPlugins |= goal.lightcone$plugin() != null;
        this.foreign |= goal.lightcone$isForeign();
        return true;
    }

    @Override
    public void clear() {
        this.goals = EMPTY;
        this.fromPlugins = false;
        this.foreign = false;
    }

    @Override
    public int size() {
        return this.goals.length;
    }

    @Override
    public Iterator<WrappedGoal> iterator() {
        return new Walk();
    }

    private final class Walk implements Iterator<WrappedGoal> {
        private WrappedGoal[] walked = GoalList.this.goals;
        private int next;
        private @Nullable WrappedGoal last;

        @Override
        public boolean hasNext() {
            if (this.walked != GoalList.this.goals) {
                this.follow(GoalList.this.goals);
            }
            return this.next < this.walked.length;
        }

        /** 還沒輪到、而且還在清單裡的各項中，從現在排最前面的繼續。原本的下一項可能被移到最後面。 */
        private void follow(final WrappedGoal[] now) {
            int resumed = now.length;
            for (int i = this.next; i < this.walked.length; ++i) {
                final int index = indexOf(now, this.walked[i]);
                if (index >= 0 && index < resumed) {
                    resumed = index;
                }
            }
            this.walked = now;
            this.next = resumed;
        }

        @Override
        public WrappedGoal next() {
            if (!this.hasNext()) {
                throw new NoSuchElementException();
            }
            this.last = this.walked[this.next++];
            return this.last;
        }

        @Override
        public void remove() {
            if (this.last == null) {
                throw new IllegalStateException();
            }
            final int index = indexOf(GoalList.this.goals, this.last);
            this.last = null;
            if (index >= 0) {
                GoalList.this.removeAt(index);
            }
        }
    }
}
