package lightcone.compat;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;

/**
 * 讓八個地點的紅石事件同時呼叫同一段外掛程式碼，直到次數夠多。
 * 事件由方塊 tick 觸發，每個地點各自進行。
 */
final class Storm {
    final AtomicInteger events = new AtomicInteger();
    /** 沒有丟例外、完整做完的次數。中途失敗的已經列在 errors，不能再算成資料遺失。 */
    final AtomicInteger done = new AtomicInteger();
    private final Set<Integer> sites = ConcurrentHashMap.newKeySet();
    private final Set<Thread> threads = ConcurrentHashMap.newKeySet();
    private final Set<String> errors = ConcurrentHashMap.newKeySet();

    private Storm() {
    }

    static Storm run(Ctx t, int minEvents, IntConsumer body) throws Exception {
        return run(t, minEvents, 40, body);
    }

    static Storm run(Ctx t, int minEvents, int minTicks, IntConsumer body) throws Exception {
        Storm storm = new Storm();
        AtomicInteger inside = new AtomicInteger();
        ExecutorService pool = t.plugin.chaos ? Executors.newFixedThreadPool(8) : null;
        int first = t.main(Ctx::tick);
        Listener listener = t.on(BlockRedstoneEvent.class, event -> {
            int site = Ctx.siteOf(event.getBlock().getLocation());
            Runnable one = () -> {
                inside.incrementAndGet();
                try {
                    body.accept(site);
                    storm.done.incrementAndGet();
                } catch (Throwable e) {
                    storm.errors.add(e.getClass().getSimpleName());
                    if (storm.errors.size() == 1) {
                        t.info("first_error", SuitePlugin.describe(e));
                    }
                } finally {
                    storm.sites.add(site);
                    storm.threads.add(Thread.currentThread());
                    storm.events.incrementAndGet();
                    inside.decrementAndGet();
                }
            };
            if (pool == null) {
                one.run();
            } else {
                pool.execute(one);
            }
        });
        int last = first;
        while (storm.events.get() < minEvents || last - first < minTicks || storm.sites.size() < Ctx.sites()) {
            t.remaining();
            Thread.sleep(25);
            last = Ctx.tick();
        }
        t.run(() -> HandlerList.unregisterAll(listener));
        if (pool != null) {
            pool.shutdown();
            pool.awaitTermination(20, TimeUnit.SECONDS);
        }
        while (inside.get() > 0) {
            t.remaining();
            Thread.sleep(5);
        }
        t.inv("enough_events", storm.events.get() >= minEvents);
        t.put("sites", storm.sites.size());
        t.put("errors", new TreeSet<>(storm.errors));
        t.info("events", storm.events.get());
        t.info("failed", storm.events.get() - storm.done.get());
        t.info("threads", storm.threads.size());
        return storm;
    }

    /** 拉長讀取和寫入之間的空檔。沒有排隊時幾乎一定會交錯。 */
    static void pause(long nanos) {
        long end = System.nanoTime() + nanos;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    /** 檢查同一時間是否只有一條執行緒在臨界區內；同一條執行緒可以重入。 */
    static final class Gauge {
        private final AtomicLong owner = new AtomicLong();
        final AtomicInteger entries = new AtomicInteger();
        final AtomicInteger overlaps = new AtomicInteger();

        void with(Runnable body) {
            long self = Thread.currentThread().threadId();
            entries.incrementAndGet();
            if (owner.get() == self) {
                body.run();
                return;
            }
            boolean clean = owner.compareAndSet(0, self);
            if (!clean) {
                overlaps.incrementAndGet();
            }
            try {
                body.run();
            } finally {
                if (clean) {
                    owner.set(0);
                }
            }
        }
    }
}
