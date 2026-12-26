package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LaterRunsTest {

    private final ArrayDeque<Runnable> global = new ArrayDeque<>();
    private final ArrayDeque<Runnable> nextTick = new ArrayDeque<>();
    private final List<String> done = new ArrayList<>();
    private boolean free = true;
    private boolean closing;
    private final LaterRuns later = new LaterRuns(this.global::add, this.nextTick::add, run -> {
        if (this.free) {
            run.run();
        }
        return this.free;
    }, () -> this.closing);

    private void add(final String... names) {
        for (final String name : names) {
            this.later.add(() -> this.done.add(name));
        }
    }

    @Test
    void 不能停住其他區域時下次再做而且順序不變() {
        this.add("甲", "乙");
        this.free = false;
        // 同一個 tick 會把佇列取到空，馬上重排的話永遠取不完
        while (!this.global.isEmpty()) {
            this.global.poll().run();
        }
        assertEquals(2, this.nextTick.size());
        assertEquals(List.of(), this.done);
        this.free = true;
        this.nextTick.forEach(Runnable::run);
        assertEquals(List.of("甲", "乙"), this.done);
    }

    @Test
    void 關閉伺服器時全域區域沒做完的都會補做一次() {
        this.add("甲", "乙", "丙");
        this.global.poll().run();
        this.closing = true;
        this.free = false;
        this.global.poll().run(); // 關閉伺服器途中遇到衝突
        assertEquals(1, this.global.size());
        this.free = true;
        assertEquals(0, this.later.finish());
        assertEquals(List.of("甲", "乙", "丙"), this.done);
        this.global.poll().run(); // 全域區域其實還在執行最後一個 tick 時也不會重複
        assertEquals(List.of("甲", "乙", "丙"), this.done);
    }

    @Test
    void 補做途中又觸發的也會執行() {
        this.later.add(() -> this.add("乙"));
        assertEquals(0, this.later.finish());
        assertEquals(List.of("乙"), this.done);
    }

    @Test
    void 其中一個出錯不影響後面的() {
        this.later.add(() -> {
            throw new IllegalStateException("測試");
        });
        this.add("乙");
        assertEquals(0, this.later.finish());
        assertEquals(List.of("乙"), this.done);
    }

    @Test
    void 有區域停不下來時回報沒做完的數量() {
        this.add("甲", "乙");
        this.free = false;
        assertEquals(2, this.later.finish());
    }
}
