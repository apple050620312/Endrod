package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;

/** 量測外掛改寫後，讀取目前執行緒與 ThreadLocal 每次多花多少時間。各做法交錯執行，輸出中位數。 */
public final class MainThreadBenchmark {

    private static final int ROUNDS = 9;
    private static final int CALLS = 20_000_000;
    private static volatile Object sink;

    private MainThreadBenchmark() {}

    private interface Loop {
        Object run(int calls);
    }

    private static double nanos(final Loop loop) {
        final long start = System.nanoTime();
        sink = loop.run(CALLS);
        return (double)(System.nanoTime() - start) / CALLS;
    }

    private static void measure(final String where) {
        final ThreadLocal<Object> own = ThreadLocal.withInitial(Object::new);
        final ThreadLocal<Object> shared = MainThreadLocal.withInitial((Supplier<Object>)Object::new);
        final Loop[] loops = {
            calls -> { Object last = null; for (int i = 0; i < calls; i++) { if (Thread.currentThread() != last) last = Thread.currentThread(); } return last; },
            calls -> { Object last = null; for (int i = 0; i < calls; i++) { if (MainThread.currentThread() != last) last = MainThread.currentThread(); } return last; },
            calls -> { int sum = 0; for (int i = 0; i < calls; i++) { sum += System.identityHashCode(own.get()); } return sum; },
            calls -> { int sum = 0; for (int i = 0; i < calls; i++) { sum += System.identityHashCode(shared.get()); } return sum; },
        };
        final String[] names = {"原本的 currentThread", "改寫後的 currentThread", "原本的 ThreadLocal.get", "改寫後的 ThreadLocal.get"};
        final double[][] results = new double[loops.length][ROUNDS];
        for (int round = -3; round < ROUNDS; round++) {
            for (int i = 0; i < loops.length; i++) {
                final double value = nanos(loops[i]);
                if (round >= 0) {
                    results[i][round] = value;
                }
            }
        }
        for (int i = 0; i < loops.length; i++) {
            Arrays.sort(results[i]);
            System.out.printf("%s　%s：%.2f ns（%.2f～%.2f）%n", where, names[i], results[i][ROUNDS / 2], results[i][0], results[i][ROUNDS - 1]);
        }
    }

    public static void main(final String[] args) throws Exception {
        final CountDownLatch bound = new CountDownLatch(1);
        final Thread server = new TickThread(() -> {
            MainThread.bind(Thread.currentThread());
            bound.countDown();
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (final InterruptedException e) {
                // 量測結束
            }
        }, "Server thread");
        server.setDaemon(true);
        server.start();
        bound.await();
        final Thread region = new TickThread(() -> {
            final PluginCalls.Scope scope = PluginCalls.begin("benchmark", false);
            try {
                measure("區域執行緒執行外掛時");
            } finally {
                PluginCalls.exit(scope);
            }
        }, "region");
        region.start();
        region.join();
        final Thread async = new Thread(() -> measure("外掛自己的執行緒"));
        async.start();
        async.join();
    }
}
