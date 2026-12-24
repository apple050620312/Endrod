package lightcone.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 關閉伺服器之後不能再恢復，所以整個流程放在同一個測試裡。 */
class MainTasksTest {

    private static int repeats;

    /** 每次執行都再提交自己，外掛常用這種方式每 tick 做一次。 */
    private static void repeat() {
        ++repeats;
        MainTasks.execute(MainTasksTest::repeat);
    }

    @Test
    void 依提交順序執行而且關閉伺服器時補做() throws Exception {
        // 丟出例外不影響後面的；執行途中新增的留到下一次
        final List<Integer> order = new ArrayList<>();
        MainTasks.queue().add(() -> { order.add(1); MainTasks.queue().add(() -> order.add(3)); });
        MainTasks.queue().add(() -> { throw new IllegalStateException("預期的例外"); });
        MainTasks.queue().add(() -> order.add(2));
        MainTasks.tick();
        assertEquals(List.of(1, 2), order);
        MainTasks.tick();
        assertEquals(List.of(1, 2, 3), order);

        // 同一個工作提交兩次就執行兩次
        final Runnable twice = () -> order.add(4);
        MainTasks.execute(twice);
        MainTasks.execute(twice);
        MainTasks.tick();
        assertEquals(List.of(1, 2, 3, 4, 4), order);

        // 關閉伺服器時還有區域在執行：先留著，不在提交的執行緒上執行
        MainTasks.close();
        MainTasks.queue().add(() -> order.add(-1));
        MainTasks.execute(() -> order.add(5));
        MainTasks.execute(MainTasksTest::repeat);
        final CompletableFuture<Integer> waiting = CompletableFuture.supplyAsync(() -> MainTasks.submit(() -> 6).join());
        while (MainTasks.queue().size() < 4) {
            Thread.onSpinWait();
        }
        MainTasks.tick();
        assertEquals(List.of(1, 2, 3, 4, 4), order);
        assertFalse(waiting.isDone());

        // 區域都停止後補做；直接放進佇列的不補做，重複提交自己的只做一次
        MainTasks.finish();
        assertEquals(List.of(1, 2, 3, 4, 4, 5), order);
        assertEquals(6, waiting.get(10, TimeUnit.SECONDS));
        assertEquals(1, repeats);

        // 之後提交的立刻執行，等待的執行緒不會卡住
        assertTrue(MainTasks.submit(() -> order.add(7)).isDone());
        MainTasks.execute(() -> MainTasks.execute(() -> order.add(8)));
        MainTasks.executeBlocking(() -> order.add(9));
        assertEquals(List.of(1, 2, 3, 4, 4, 5, 7, 8, 9), order);
    }
}
