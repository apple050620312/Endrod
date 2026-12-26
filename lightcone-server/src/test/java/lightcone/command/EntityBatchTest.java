package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class EntityBatchTest {

    /** 一個對象排到的工作。 */
    private record Work(Consumer<String> run, Consumer<String> retired) {}

    private final Map<String, Work> waiting = new LinkedHashMap<>();
    private final List<List<EntityBatch.Done<String, Integer>>> reports = new ArrayList<>();

    private void run(final Function<String, Integer> work, final String... targets) {
        EntityBatch.run(List.of(targets), (target, run, retired) -> {
            if (target.startsWith("這裡")) {
                run.accept(target);
                return true;
            }
            if (target.startsWith("消失")) {
                return false;
            }
            this.waiting.put(target, new Work(run, retired));
            return true;
        }, work, this.reports::add);
    }

    private void finish(final String target) {
        this.waiting.remove(target).run.accept(target);
    }

    @Test
    void 全部做完才回報一次而且順序不變() {
        this.run(String::length, "甲", "這裡乙", "丙丙");
        assertEquals(List.of(), this.reports);
        this.finish("丙丙");
        assertEquals(List.of(), this.reports);
        this.finish("甲");
        assertEquals(List.of(List.of(new EntityBatch.Done<>("甲", 1), new EntityBatch.Done<>("這裡乙", 3), new EntityBatch.Done<>("丙丙", 2))), this.reports);
    }

    @Test
    void 當場做完的也只回報一次() {
        this.run(String::length, "這裡甲", "這裡乙");
        assertEquals(1, this.reports.size());
        assertEquals(2, this.reports.getFirst().size());
    }

    @Test
    void 離開世界的不在結果裡() {
        this.run(String::length, "甲", "消失乙", "丙");
        final Work gone = this.waiting.remove("甲");
        gone.retired.accept("甲");
        this.finish("丙");
        assertEquals(List.of(List.of(new EntityBatch.Done<>("丙", 1))), this.reports);
        this.reports.clear();
        this.run(String::length, "消失甲");
        assertEquals(List.of(List.of()), this.reports);
    }

    @Test
    void 當場執行的出錯時後面的照做而且最後丟出() {
        final IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> this.run(target -> {
            if (target.contains("壞")) {
                throw new IllegalStateException(target);
            }
            return target.length();
        }, "這裡壞一", "這裡乙", "丙", "這裡壞二"));
        assertEquals("這裡壞一", thrown.getMessage());
        assertEquals("這裡壞二", thrown.getSuppressed()[0].getMessage());
        assertEquals(List.of(), this.reports);
        this.finish("丙");
        assertEquals(List.of(List.of(new EntityBatch.Done<>("這裡乙", 3), new EntityBatch.Done<>("丙", 1))), this.reports);
    }

    @Test
    void 沒有對象也會回報() {
        this.run(String::length);
        assertEquals(List.of(List.of()), this.reports);
    }

    @Test
    void 其中一個出錯時其他的照樣回報() {
        this.run(target -> {
            if (target.equals("壞")) {
                throw new IllegalStateException("測試");
            }
            return 0;
        }, "壞", "好");
        assertThrows(IllegalStateException.class, () -> this.finish("壞"));
        this.finish("好");
        assertEquals(List.of(List.of(new EntityBatch.Done<>("好", 0))), this.reports);
    }
}
