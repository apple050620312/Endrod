package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.world.level.timers.TimerCallback;
import net.minecraft.world.level.timers.TimerQueue;
import org.junit.jupiter.api.Test;

/** {@code schedule} 的項目到期時不能停住其他區域，就會晚幾個 tick 才執行。 */
class ScheduleTest {

    private final TimerQueue<List<String>> queue = new TimerQueue<>();
    private final List<String> done = new ArrayList<>();

    private record Call(String text, Runnable then) implements TimerCallback<List<String>> {
        @Override
        public void handle(final List<String> done, final TimerQueue<List<String>> queue, final long time) {
            done.add(this.text);
            this.then.run();
        }

        @Override
        public MapCodec<? extends TimerCallback<List<String>>> codec() {
            throw new UnsupportedOperationException();
        }
    }

    private void schedule(final String id, final long time, final String text) {
        this.schedule(id, time, text, () -> {});
    }

    private void schedule(final String id, final long time, final String text, final Runnable then) {
        this.queue.schedule(id, time, new Call(text, then));
    }

    private void checkEmpty(final long now) {
        assertEquals(Set.of(), this.queue.getEventsIds());
        assertFalse(this.queue.lightcone$isDue(now));
    }

    @Test
    void 晚執行之後名稱也會移除() {
        this.schedule("a", 5, "a");
        this.queue.tick(this.done, 7);
        assertEquals(List.of("a"), this.done);
        this.checkEmpty(7);
        assertEquals(0, this.queue.remove("a"));
        this.queue.tick(this.done, 8);
        assertEquals(List.of("a"), this.done);
    }

    @Test
    void 補做的順序和逐個時刻執行相同而且各執行一次() {
        this.schedule("丙", 6, "丙6");
        this.schedule("甲", 5, "甲5");
        this.schedule("甲", 7, "甲7");
        this.schedule("乙", 5, "乙5");
        this.schedule("甲", 8, "甲8");
        this.queue.tick(this.done, 7);
        assertEquals(List.of("甲5", "乙5", "丙6", "甲7"), this.done);
        // 留下的只有還沒到期的那一個
        assertEquals(1, this.queue.remove("甲"));
        this.checkEmpty(8);
    }

    @Test
    void 補做途中清除或重新排程() {
        final long now = 7;
        this.schedule("清除", 5, "清除", () -> assertEquals(1, this.queue.remove("乙")));
        this.schedule("乙", 6, "乙");
        this.schedule("重複", 5, "重複", () -> this.schedule("重複", now + 1, "重複第二次"));
        this.queue.tick(this.done, now);
        assertEquals(List.of("清除", "重複"), this.done);
        assertEquals(Set.of("重複"), this.queue.getEventsIds());
        this.queue.tick(this.done, now + 1);
        assertEquals(List.of("清除", "重複", "重複第二次"), this.done);
        this.checkEmpty(now + 1);
    }
}
