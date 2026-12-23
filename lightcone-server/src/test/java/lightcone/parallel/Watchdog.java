package lightcone.parallel;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 在獨立執行緒執行測試內容；逾時就印出所有執行緒的堆疊並讓測試失敗。 */
final class Watchdog {

    interface Body {
        void run() throws Throwable;
    }

    private Watchdog() {
    }

    static void run(long timeoutSeconds, Body body) throws Throwable {
        Task task = start("測試主體", body);
        task.join(timeoutSeconds);
    }

    static Task start(String name, Body body) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                body.run();
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return new Task(thread, done);
    }

    record Task(Thread thread, CompletableFuture<Void> done) {
        void join(long timeoutSeconds) throws Throwable {
            try {
                done.get(timeoutSeconds, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw e.getCause();
            } catch (TimeoutException e) {
                StringBuilder dump = new StringBuilder("逾時：" + thread.getName() + "\n");
                for (ThreadInfo info : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                    dump.append(info);
                }
                System.err.println(dump);
                throw new AssertionError(thread.getName() + " 超過 " + timeoutSeconds + " 秒沒有結束，堆疊已印出");
            }
        }
    }
}
