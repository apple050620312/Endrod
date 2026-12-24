package lightcone.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.junit.jupiter.api.Test;

/** 走訪行為清單的途中，別的外掛會增減同一份清單。 */
class GoalListTest {

    private static final class Named extends Goal {
        private final String name;

        private Named(final String name) {
            this.name = name;
        }

        @Override
        public boolean canUse() {
            return false;
        }

        @Override
        public String toString() {
            return this.name;
        }
    }

    private static WrappedGoal goal(final String name) {
        return new WrappedGoal(1, new Named(name));
    }

    private static Set<WrappedGoal> list(final WrappedGoal... goals) {
        final Set<WrappedGoal> list = new GoalList();
        for (final WrappedGoal goal : goals) {
            assertTrue(list.add(goal));
        }
        return list;
    }

    private static String names(final Iterable<WrappedGoal> goals) {
        final StringBuilder names = new StringBuilder();
        goals.forEach(goal -> names.append(goal.getGoal()));
        return names.toString();
    }

    /** 走訪整份清單，每一項執行一次 {@code during}。 */
    private static String walk(final Set<WrappedGoal> list, final Consumer<WrappedGoal> during) {
        final List<WrappedGoal> seen = new ArrayList<>();
        for (final WrappedGoal goal : list) {
            seen.add(goal);
            during.accept(goal);
        }
        return names(seen);
    }

    private final WrappedGoal a = goal("a");
    private final WrappedGoal b = goal("b");
    private final WrappedGoal c = goal("c");
    private final WrappedGoal d = goal("d");

    @Test
    void keepsTheOrderAndRejectsTheSameGoalTwice() {
        final Set<WrappedGoal> list = list(this.c, this.a, this.b);
        assertFalse(list.add(new WrappedGoal(9, this.a.getGoal())));
        assertEquals("cab", names(list));
        assertEquals(3, list.size());
        assertTrue(list.remove(this.a));
        assertFalse(list.remove(this.a));
        assertEquals("cb", names(list));
        list.clear();
        assertTrue(list.isEmpty());
        assertEquals("", names(list));
    }

    @Test
    void skipsGoalsRemovedBeforeTheirTurn() {
        for (final List<WrappedGoal> removed : List.of(List.of(this.b), List.of(this.b, this.c), List.of(this.a, this.b), List.of(this.b, this.c, this.d))) {
            final Set<WrappedGoal> list = list(this.a, this.b, this.c, this.d);
            final String expected = "a" + names(List.of(this.b, this.c, this.d).stream().filter(goal -> !removed.contains(goal)).toList());
            assertEquals(expected, walk(list, goal -> removed.forEach(list::remove)), () -> "移除 " + names(removed));
        }
    }

    @Test
    void visitsEveryOtherGoalOnceWhenFinishedOnesAreRemoved() {
        final Set<WrappedGoal> list = list(this.a, this.b, this.c, this.d);
        assertEquals("abcd", walk(list, list::remove));
        assertTrue(list.isEmpty());
    }

    /** 和 fastutil 的集合相同：還有下一項時，加在後面的會輪到；已經是最後一項時不會。 */
    @Test
    void visitsGoalsAddedBehindUnlessTheWalkIsAtTheEnd() {
        final Set<WrappedGoal> list = list(this.a, this.b);
        assertEquals("abc", walk(list, goal -> {
            if (goal == this.a) {
                list.add(this.c);
            } else if (goal == this.c) {
                list.add(this.d);
            }
        }));
        assertEquals("abcd", names(list));
    }

    @Test
    void handlesRemovingAndAddingAtOnce() {
        final Set<WrappedGoal> list = list(this.a, this.b, this.c);
        assertEquals("acd", walk(list, goal -> {
            if (goal == this.a) {
                list.remove(this.a);
                list.remove(this.b);
                list.add(this.d);
            }
        }));
        assertEquals("cd", names(list));
    }

    /** 外掛把下一項移到最後面，中間還沒輪到的不可以被跳過。 */
    @Test
    void keepsTheRestWhenTheNextGoalMovesToTheEnd() {
        final Set<WrappedGoal> list = list(this.a, this.b, this.c, this.d);
        assertEquals("acdb", walk(list, goal -> {
            if (goal == this.a) {
                list.remove(this.b);
                list.add(this.b);
            }
        }));
        assertEquals("acdb", names(list));
    }

    /** 外掛拿掉之後又放回同一個行為：兩項相等，但原本那一項已經不在。 */
    @Test
    void tellsAReplacedEntryFromTheNewOne() {
        final Set<WrappedGoal> list = list(this.a, this.b);
        final WrappedGoal again = new WrappedGoal(1, this.a.getGoal());
        assertTrue(GoalList.holds(list, this.a));
        list.remove(this.a);
        assertFalse(GoalList.holds(list, this.a));
        list.add(again);
        assertTrue(list.contains(this.a));
        assertFalse(GoalList.holds(list, this.a));
        assertTrue(GoalList.holds(list, again));
        assertTrue(GoalList.holds(new java.util.LinkedHashSet<>(list), again));
    }

    @Test
    void removesThroughTheIteratorAndByCondition() {
        final Set<WrappedGoal> list = list(this.a, this.b, this.c, this.d);
        final Iterator<WrappedGoal> walk = list.iterator();
        assertThrows(IllegalStateException.class, walk::remove);
        walk.next();
        walk.next();
        walk.remove();
        assertThrows(IllegalStateException.class, walk::remove);
        assertEquals("c", walk.next().getGoal().toString());
        assertEquals("acd", names(list));
        assertTrue(list.removeIf(goal -> goal != this.c));
        assertFalse(list.removeIf(goal -> goal != this.c));
        assertEquals("c", names(list));
        assertEquals("d", walk(list(this.d), goal -> { }));
        assertThrows(NoSuchElementException.class, () -> new GoalList().iterator().next());
    }

    @Test
    void ownGoalsNeverNeedToWait() {
        final Set<WrappedGoal> list = list(this.a, this.b);
        assertEquals(null, GoalList.plugin(list, false));
        assertEquals(null, GoalList.plugin(new java.util.LinkedHashSet<>(list), true));
    }
}
