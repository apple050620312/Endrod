package lightcone.compat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import lightcone.compat.Events.Async;
import lightcone.compat.Events.Other;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.scheduler.BukkitTask;

/** 鎖與等待。在原版上不會卡住的寫法，這裡也不可以卡住。 */
final class LockCases {
    private LockCases() {
    }

    static void add(Catalog c) {
        c.heavy("lock.fire-event-while-locked", "持有外掛自己的鎖時觸發事件，監聽者與同步工作也要同一把鎖", t -> {
            Object lock = new Object();
            int[] value = {0};
            AtomicInteger expected = new AtomicInteger();
            t.on(Other.class, e -> {
                synchronized (lock) {
                    int old = value[0];
                    Storm.pause(5_000);
                    value[0] = old + 1;
                    expected.incrementAndGet();
                }
            });
            BukkitTask task = t.main(() -> Bukkit.getScheduler().runTaskTimer(t.plugin, () -> {
                synchronized (lock) {
                    new Other(new ArrayList<>()).callEvent();
                }
            }, 1, 1));
            t.cleanup(task::cancel);
            Storm.run(t, 3000, site -> {
                if (site % 2 == 0) {
                    synchronized (lock) {
                        Storm.pause(10_000);
                        new Other(new ArrayList<>()).callEvent();
                    }
                } else {
                    new Other(new ArrayList<>()).callEvent();
                }
            });
            task.cancel();
            t.ticks(2);
            t.put("lost", expected.get() - value[0]);
        });

        c.heavy("lock.remote-write-while-locked", "持有自己的鎖時改別的地點的方塊，其他地點的事件正在等同一把鎖", t -> {
            Object lock = new Object();
            List<Block> blocks = t.main(() -> {
                List<Block> list = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    list.add(t.temp(t.block(site, 1, 0, 1), Material.WHITE_WOOL));
                }
                return list;
            });
            AtomicInteger wrong = new AtomicInteger();
            Storm.run(t, 1000, site -> {
                synchronized (lock) {
                    Block block = blocks.get((site + 1) % blocks.size());
                    Material next = block.getType() == Material.WHITE_WOOL ? Material.BLACK_WOOL : Material.WHITE_WOOL;
                    block.setType(next);
                    Storm.pause(5_000);
                    if (block.getType() != next) {
                        wrong.incrementAndGet();
                    }
                }
            });
            t.put("wrong", wrong.get());
        });

        c.heavy("lock.try-lock-never-fails", "同步事件之間 tryLock 一定成功，因為原版同一時間只有一個處理函式", t -> {
            ReentrantLock lock = new ReentrantLock();
            AtomicInteger failed = new AtomicInteger();
            Storm.run(t, 3000, site -> {
                if (!lock.tryLock()) {
                    failed.incrementAndGet();
                    return;
                }
                try {
                    Storm.pause(20_000);
                } finally {
                    lock.unlock();
                }
            });
            t.put("failed", failed.get());
        });

        c.heavy("lock.shared-with-async", "事件與非同步執行緒搶同一把鎖，計數正確也不會卡住", t -> {
            Object lock = new Object();
            Map<String, Integer> data = new HashMap<>();
            AtomicInteger async = new AtomicInteger();
            boolean[] stop = {false};
            CountDownLatch ended = new CountDownLatch(4);
            for (int i = 0; i < 4; i++) {
                Bukkit.getScheduler().runTaskAsynchronously(t.plugin, () -> {
                    try {
                        while (true) {
                            synchronized (lock) {
                                if (stop[0]) {
                                    return;
                                }
                                data.merge("n", 1, Integer::sum);
                                async.incrementAndGet();
                            }
                            Storm.pause(50_000);
                        }
                    } finally {
                        ended.countDown();
                    }
                });
            }
            Storm storm;
            try {
                storm = Storm.run(t, 3000, site -> {
                    synchronized (lock) {
                        data.merge("n", 1, Integer::sum);
                    }
                });
            } finally {
                synchronized (lock) {
                    stop[0] = true;
                }
            }
            t.put("async_ended", ended.await(10, TimeUnit.SECONDS));
            t.put("lost", storm.done.get() + async.get() - data.get("n"));
            t.inv("async_worked", async.get() > 500);
        });

        c.add("lock.async-waits-for-sync", "五十個非同步工作同時等待 callSyncMethod，全部完成", t -> {
            List<CompletableFuture<Integer>> all = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                int n = i;
                CompletableFuture<Integer> done = new CompletableFuture<>();
                all.add(done);
                Bukkit.getScheduler().runTaskAsynchronously(t.plugin, () -> Ctx.complete(done, () -> {
                    int first = Bukkit.getScheduler().callSyncMethod(t.plugin, () -> n).get();
                    return first + Bukkit.getScheduler().callSyncMethod(t.plugin, () -> 1).get();
                }));
            }
            int sum = 0;
            for (CompletableFuture<Integer> done : all) {
                sum += t.await(done);
            }
            t.put("sum", sum);
        });

        c.add("lock.event-waits-for-async", "事件處理函式等待非同步工作的結果，同一個 tick 內完成", t -> {
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                List<Object> out = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    out.add(t.inEvent(site, () -> {
                        int before = Ctx.tick();
                        int value = CompletableFuture.supplyAsync(() -> {
                            Storm.pause(5_000_000);
                            return 42;
                        }, pool).get(10, TimeUnit.SECONDS);
                        return value + " " + (Ctx.tick() - before);
                    }));
                }
                t.put("events", out);
                t.put("task", t.main(() -> CompletableFuture.supplyAsync(() -> 7, pool).get(10, TimeUnit.SECONDS)));
            } finally {
                pool.shutdown();
            }
        });

        c.add("lock.event-waits-for-async-task", "事件處理函式把工作交給已經在執行的 runTaskAsynchronously 工作並等待結果", t -> {
            BlockingQueue<Runnable> inbox = new LinkedBlockingQueue<>();
            AtomicBoolean stop = new AtomicBoolean();
            CountDownLatch started = new CountDownLatch(1);
            Bukkit.getScheduler().runTaskAsynchronously(t.plugin, () -> {
                started.countDown();
                try {
                    while (!stop.get()) {
                        Runnable job = inbox.poll(50, TimeUnit.MILLISECONDS);
                        if (job != null) {
                            job.run();
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                t.put("started", started.await(10, TimeUnit.SECONDS));
                List<Object> out = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    out.add(t.inEvent(site, () -> {
                        CompletableFuture<Boolean> done = new CompletableFuture<>();
                        inbox.add(() -> done.complete(Bukkit.isPrimaryThread()));
                        return done.get(10, TimeUnit.SECONDS);
                    }));
                }
                t.put("on_primary", out);
            } finally {
                stop.set(true);
            }
        });

        c.add("lock.event-waits-for-async-event", "處理函式等待的非同步工作會觸發非同步事件，監聽者不可以被擋住", t -> {
            AtomicInteger handled = new AtomicInteger();
            t.on(Async.class, e -> handled.incrementAndGet());
            java.util.concurrent.Callable<Boolean> body = () -> {
                CompletableFuture<Boolean> done = new CompletableFuture<>();
                Thread thread = new Thread(() -> Ctx.complete(done, () -> new Async().callEvent()), "compat-own-thread");
                thread.start();
                return done.get(10, TimeUnit.SECONDS);
            };
            t.put("in_event", t.inEvent(6, body));
            t.put("in_task", t.main(body));
            t.put("handled", handled.get());
        });

        c.heavy("lock.many-events-wait", "多個地點的事件都在等非同步結果，全部完成而且沒有逾時", t -> {
            ExecutorService pool = Executors.newFixedThreadPool(4);
            AtomicInteger good = new AtomicInteger();
            try {
                Storm storm = Storm.run(t, 1000, site -> {
                    try {
                        good.addAndGet(CompletableFuture.supplyAsync(() -> 1, pool).get(10, TimeUnit.SECONDS));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
                t.put("unfinished", storm.events.get() - good.get());
            } finally {
                pool.shutdown();
            }
        });

        c.add("lock.semaphore-handover", "同步與非同步輪流用 Semaphore 交棒二十次", t -> {
            Semaphore toAsync = new Semaphore(0);
            Semaphore toSync = new Semaphore(0);
            List<String> log = t.trace();
            Bukkit.getScheduler().runTaskAsynchronously(t.plugin, () -> {
                for (int i = 0; i < 20; i++) {
                    try {
                        if (!toAsync.tryAcquire(10, TimeUnit.SECONDS)) {
                            return;
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                    log.add("a" + i);
                    toSync.release();
                }
            });
            t.put("ok", t.main(() -> {
                boolean ok = true;
                for (int i = 0; i < 20; i++) {
                    log.add("s" + i);
                    toAsync.release();
                    ok &= toSync.tryAcquire(10, TimeUnit.SECONDS);
                }
                return ok;
            }));
            t.put("steps", log.size());
            t.put("alternating", java.util.stream.IntStream.range(0, log.size()).allMatch(i -> log.get(i).equals((i % 2 == 0 ? "s" : "a") + i / 2)));
        });

        c.heavy("lock.two-locks", "事件依相同順序取得兩把鎖，並在持鎖時讀取別的地點", t -> {
            Object outer = new Object();
            Object inner = new Object();
            int[] value = {0};
            Storm storm = Storm.run(t, 800, site -> {
                synchronized (outer) {
                    int old = value[0];
                    synchronized (inner) {
                        Ctx.site((site + 2) % Ctx.sites()).add(0, -1, 0).getBlock().getType();
                    }
                    value[0] = old + 1;
                }
            });
            t.put("lost", storm.done.get() - value[0]);
        });
    }
}
