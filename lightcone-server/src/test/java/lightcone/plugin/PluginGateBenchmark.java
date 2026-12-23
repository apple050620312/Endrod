package lightcone.plugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** 量測沒有競爭與競爭時的成本；各做法交錯執行，輸出中位數與最小、最大值。 */
public final class PluginGateBenchmark {

    private interface Section {
        void run(int work);
    }

    private static final int ROUNDS = Integer.getInteger("lightcone.benchmark.rounds", 7);
    private static final long SLICE_NANOS = Long.getLong("lightcone.benchmark.sliceMillis", 200) * 1_000_000L;
    private static volatile long sink;
    private static double iterationsPerNano;

    private PluginGateBenchmark() {
    }

    private static long work(int iterations) {
        long x = iterations + 1;
        for (int i = 0; i < iterations; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
        }
        return x;
    }

    private static void calibrate() {
        for (int i = 0; i < 20; i++) {
            long start = System.nanoTime();
            sink = work(5_000_000);
            iterationsPerNano = 5_000_000.0 / (System.nanoTime() - start);
        }
    }

    private static String summary(List<Double> values, String format) {
        double[] sorted = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return String.format(Locale.ROOT, format + "（" + format + "～" + format + "）",
            sorted[sorted.length / 2], sorted[0], sorted[sorted.length - 1]);
    }

    private static double nanosPerCall(Runnable call) {
        int batch = 2_000;
        long calls = 0;
        long start = System.nanoTime();
        long now;
        do {
            for (int i = 0; i < batch; i++) {
                call.run();
            }
            calls += batch;
            now = System.nanoTime();
        } while (now - start < SLICE_NANOS);
        return (double) (now - start) / calls;
    }

    private static void check(boolean actual, boolean expected) {
        if (actual != expected) {
            throw new AssertionError("擁有權判斷錯誤");
        }
    }

    private static void single() {
        PluginGate<String> gate = new PluginGate<>(GateConfig.DEFAULT, System.err::println);
        ReentrantLock lock = new ReentrantLock();
        Object monitor = new Object();
        gate.beginRegion("甲");
        String[] names = {"空迴圈", "safepoint", "checkOwned", "enter+exit", "巢狀 enter+exit", "ReentrantLock", "synchronized",
            "獨占中 touchForeign", "獨占中 mayAccess 別區", "mayAccess 自己的區域", "mayAccess 別區",
            "holdToken+safepoint", "keepToken+safepoint", "已持有時 keepToken"};
        Runnable[] calls = {
            () -> { },
            gate::safepoint,
            gate::checkOwned,
            () -> {
                gate.enter("外掛");
                gate.exit();
            },
            () -> {
                gate.enter("外掛");
                gate.exit();
            },
            () -> {
                lock.lock();
                lock.unlock();
            },
            () -> {
                synchronized (monitor) {
                    sink++;
                }
            },
            () -> gate.touchForeign("乙"),
            () -> check(gate.mayAccess("乙"), true),
            () -> check(gate.mayAccess("甲"), true),
            () -> check(gate.mayAccess("乙"), false),
            () -> {
                gate.holdToken("外掛");
                gate.safepoint();
            },
            () -> {
                gate.keepToken("外掛");
                gate.safepoint();
            },
            () -> gate.keepToken("外掛"),
        };
        List<List<Double>> results = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            results.add(new ArrayList<>());
        }
        for (int round = -2; round < ROUNDS; round++) {
            for (int i = 0; i < names.length; i++) {
                boolean nested = i == 4 || i == 7 || i == 8;
                if (nested) {
                    gate.enter("外層");
                }
                if (i == 8) {
                    gate.touchForeign("乙");
                }
                double nanos = nanosPerCall(calls[i]);
                gate.safepoint();
                if (nested) {
                    gate.exit();
                    gate.safepoint();
                }
                if (round >= 0) {
                    results.get(i).add(nanos);
                }
            }
        }
        for (int i = 0; i < names.length; i++) {
            System.out.println("  " + names[i] + "：" + summary(results.get(i), "%.2f") + " ns");
        }
        gate.endRegion();
    }

    private static double throughput(Section section, PluginGate<Integer> gate, int threads, int inside, int outside)
        throws InterruptedException {
        AtomicLong total = new AtomicLong();
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> all = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Integer region = i;
            Thread thread = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                long calls = 0;
                long end = System.nanoTime() + SLICE_NANOS;
                if (gate != null) {
                    gate.beginRegion(region);
                }
                while (System.nanoTime() < end) {
                    section.run(inside);
                    if (outside > 0) {
                        sink = work(outside);
                    }
                    calls++;
                }
                if (gate != null) {
                    gate.endRegion();
                }
                total.addAndGet(calls);
            });
            all.add(thread);
            thread.start();
        }
        long start = System.nanoTime();
        go.countDown();
        for (Thread thread : all) {
            thread.join();
        }
        return total.get() * 1e6 / (System.nanoTime() - start);
    }

    private static void contended(int threads, double micros, double outsideRatio) throws InterruptedException {
        int inside = (int) (micros * 1000 * iterationsPerNano);
        int outside = (int) (inside * outsideRatio);
        PluginGate<Integer> gate = new PluginGate<>(GateConfig.DEFAULT, System.err::println);
        ReentrantLock lock = new ReentrantLock();
        Object monitor = new Object();
        List<Section> sections = List.of(
            n -> {
                gate.enter("外掛");
                sink = work(n);
                gate.exit();
                gate.safepoint();
            },
            n -> {
                lock.lock();
                sink = work(n);
                lock.unlock();
            },
            n -> {
                synchronized (monitor) {
                    sink = work(n);
                }
            });
        String[] names = {"PluginGate", "ReentrantLock", "synchronized"};
        List<List<Double>> results = Arrays.asList(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (int round = -1; round < ROUNDS; round++) {
            for (int i = 0; i < names.length; i++) {
                double value = throughput(sections.get(i), i == 0 ? gate : null, threads, inside, outside);
                if (round >= 0) {
                    results.get(i).add(value);
                }
            }
        }
        System.out.printf("%d 執行緒 %.1f µs 外部 %.0f 倍：", threads, micros, outsideRatio);
        for (int i = 0; i < names.length; i++) {
            System.out.print(names[i] + " " + summary(results.get(i), "%.0f") + "　");
        }
        System.out.println("次/ms");
    }

    /** 不給參數就全部量；或指定：執行緒數 處理函式微秒數 外部工作倍數。 */
    public static void main(String[] args) throws InterruptedException {
        calibrate();
        if (args.length == 3) {
            contended(Integer.parseInt(args[0]), Double.parseDouble(args[1]), Double.parseDouble(args[2]));
            return;
        }
        single();
        for (double outside : new double[] {0, 3}) {
            for (int threads : new int[] {1, 4, 8}) {
                for (double micros : new double[] {0.2, 1, 5}) {
                    contended(threads, micros, outside);
                }
            }
        }
    }
}
