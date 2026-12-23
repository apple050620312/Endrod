package lightcone.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** 排程。 */
final class SchedulerCases {
    private SchedulerCases() {
    }

    private static BukkitScheduler scheduler() {
        return Bukkit.getScheduler();
    }

    static void add(Catalog c) {
        c.add("sched.run-task-order", "同一個 tick 內多個 runTask 依登記順序執行", t -> {
            List<String> log = t.trace();
            t.run(() -> {
                int now = Ctx.tick();
                for (int i = 0; i < 6; i++) {
                    int n = i;
                    scheduler().runTask(t.plugin, () -> log.add(n + "@" + (Ctx.tick() - now)));
                }
                log.add("登記完");
            });
            t.ticks(4);
            t.put("log", log);
        });

        c.add("sched.later-delays", "runTaskLater 在指定的 tick 執行，延遲 0 與 1 的差別", t -> {
            List<String> log = t.trace();
            t.run(() -> {
                int now = Ctx.tick();
                for (int delay : new int[] {10, 5, 2, 1, 0}) {
                    scheduler().runTaskLater(t.plugin, () -> log.add(delay + "@" + (Ctx.tick() - now)), delay);
                }
            });
            t.ticks(14);
            t.put("log", log);
        });

        c.add("sched.timer-interval", "runTaskTimer 的首次延遲與間隔固定", t -> {
            List<Integer> at = new ArrayList<>();
            CompletableFuture<Void> done = new CompletableFuture<>();
            t.run(() -> {
                int now = Ctx.tick();
                AtomicReference<BukkitTask> task = new AtomicReference<>();
                task.set(scheduler().runTaskTimer(t.plugin, () -> {
                    at.add(Ctx.tick() - now);
                    if (at.size() == 8) {
                        task.get().cancel();
                        done.complete(null);
                    }
                }, 2, 3));
            });
            t.await(done);
            t.put("ticks", at);
        });

        c.add("sched.mixed-order", "計時器與單次工作落在同一個 tick 時的先後順序", t -> {
            List<String> log = t.trace();
            t.run(() -> {
                int now = Ctx.tick();
                List<BukkitTask> timers = new ArrayList<>();
                scheduler().runTaskLater(t.plugin, () -> log.add("A@" + (Ctx.tick() - now)), 2);
                timers.add(scheduler().runTaskTimer(t.plugin, () -> log.add("B@" + (Ctx.tick() - now)), 2, 2));
                scheduler().runTaskLater(t.plugin, () -> log.add("C@" + (Ctx.tick() - now)), 4);
                timers.add(scheduler().runTaskTimer(t.plugin, () -> log.add("D@" + (Ctx.tick() - now)), 1, 1));
                scheduler().runTaskLater(t.plugin, () -> {
                    log.add("E@" + (Ctx.tick() - now));
                    timers.forEach(BukkitTask::cancel);
                }, 6);
            });
            t.ticks(12);
            t.put("log", log);
        });

        c.add("sched.cancel-self", "計時器在自己的工作內取消自己：BukkitRunnable、BukkitTask、cancelTask 三種寫法", t -> {
            AtomicInteger[] runs = {new AtomicInteger(), new AtomicInteger(), new AtomicInteger()};
            List<Boolean> state = new ArrayList<>();
            t.run(() -> {
                new BukkitRunnable() {
                    @Override
                    public void run() {
                        if (runs[0].incrementAndGet() == 3) {
                            cancel();
                            state.add(isCancelled());
                        }
                    }
                }.runTaskTimer(t.plugin, 1, 1);
                scheduler().runTaskTimer(t.plugin, task -> {
                    if (runs[1].incrementAndGet() == 3) {
                        task.cancel();
                        state.add(task.isCancelled());
                    }
                }, 1, 1);
                int[] number = {0};
                number[0] = scheduler().scheduleSyncRepeatingTask(t.plugin, () -> {
                    if (runs[2].incrementAndGet() == 3) {
                        scheduler().cancelTask(number[0]);
                    }
                }, 1, 1);
            });
            t.ticks(12);
            t.put("runs", List.of(runs[0].get(), runs[1].get(), runs[2].get()));
            t.put("cancelled", state);
        });

        c.add("sched.cancel-other-same-tick", "先執行的工作取消同一個 tick 稍後要執行的工作", t -> {
            List<String> log = t.trace();
            t.run(() -> {
                AtomicReference<BukkitTask> victim = new AtomicReference<>();
                scheduler().runTaskLater(t.plugin, () -> {
                    log.add("first");
                    victim.get().cancel();
                }, 2);
                victim.set(scheduler().runTaskLater(t.plugin, () -> log.add("victim"), 2));
                scheduler().runTaskLater(t.plugin, () -> log.add("last"), 2);
            });
            t.ticks(6);
            t.put("log", log);
        });

        c.add("sched.cancel-from-async", "非同步執行緒取消同步計時器後不會再執行", t -> {
            AtomicInteger runs = new AtomicInteger();
            BukkitTask task = t.main(() -> scheduler().runTaskTimer(t.plugin, () -> runs.incrementAndGet(), 1, 1));
            t.ticks(5);
            t.async(() -> {
                task.cancel();
                return null;
            });
            t.ticks(2);
            int after = runs.get();
            t.ticks(10);
            t.inv("ran_before_cancel", after >= 3);
            t.put("extra_runs", runs.get() - after);
            t.put("cancelled", task.isCancelled());
        });

        c.add("sched.call-sync-method", "非同步工作用 callSyncMethod 取得主執行緒的結果，連續二十次", t -> {
            List<Object> out = t.async(() -> {
                int sum = 0;
                boolean primary = true;
                boolean forward = true;
                int last = -1;
                for (int i = 0; i < 20; i++) {
                    int n = i;
                    Future<int[]> future = scheduler().callSyncMethod(t.plugin, () -> new int[] {n, Bukkit.isPrimaryThread() ? 1 : 0, Ctx.tick()});
                    int[] got = future.get();
                    sum += got[0];
                    primary &= got[1] == 1;
                    forward &= got[2] >= last;
                    last = got[2];
                }
                return List.of(sum, primary, forward, Bukkit.isPrimaryThread());
            });
            t.put("result", out);
        });

        c.add("sched.call-sync-method-exception", "callSyncMethod 內的例外由 get() 以 ExecutionException 帶出", t -> {
            String got = t.async(() -> {
                try {
                    scheduler().callSyncMethod(t.plugin, () -> {
                        throw new IllegalArgumentException("x");
                    }).get();
                    return "none";
                } catch (ExecutionException e) {
                    return "ExecutionException<" + e.getCause().getClass().getSimpleName() + ">";
                }
            });
            t.put("thrown", got);
        });

        c.add("sched.call-sync-method-on-main", "在主執行緒呼叫 callSyncMethod 不會立刻執行", t -> {
            List<String> log = t.trace();
            Future<Integer> future = t.main(() -> {
                Future<Integer> f = scheduler().callSyncMethod(t.plugin, () -> {
                    log.add("called");
                    return 7;
                });
                log.add("done=" + f.isDone());
                return f;
            });
            t.put("value", t.await(future));
            t.put("log", log);
        });

        c.add("sched.primary-thread", "各種入口的 Bukkit.isPrimaryThread()", t -> {
            t.put("run_task", t.main(Bukkit::isPrimaryThread));
            t.put("async_task", t.async(Bukkit::isPrimaryThread));
            t.put("own_thread", Bukkit.isPrimaryThread());
            t.put("natural_event", t.inEvent(3, Bukkit::isPrimaryThread));
            t.put("move_event", t.inMove(Ctx.bot(4, 0), e -> Bukkit.isPrimaryThread()));
            CompletableFuture<Boolean> later = new CompletableFuture<>();
            CompletableFuture<Boolean> timer = new CompletableFuture<>();
            CompletableFuture<Boolean> command = new CompletableFuture<>();
            CompletableFuture<Boolean> chunk = new CompletableFuture<>();
            CompletableFuture<Boolean> executor = new CompletableFuture<>();
            t.plugin.hook("compatact", (sender, label, args) -> command.complete(Bukkit.isPrimaryThread()));
            t.run(() -> {
                scheduler().runTaskLater(t.plugin, () -> later.complete(Bukkit.isPrimaryThread()), 1);
                scheduler().runTaskTimer(t.plugin, task -> {
                    timer.complete(Bukkit.isPrimaryThread());
                    task.cancel();
                }, 1, 1);
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "compatact");
                Ctx.world().getChunkAtAsync(t.remote(0)).thenAccept(x -> chunk.complete(Bukkit.isPrimaryThread()));
            });
            scheduler().getMainThreadExecutor(t.plugin).execute(() -> executor.complete(Bukkit.isPrimaryThread()));
            t.put("later", t.await(later));
            t.put("timer", t.await(timer));
            t.put("command", t.await(command));
            t.put("chunk_callback", t.await(chunk));
            t.put("main_executor", t.await(executor));
        });

        c.add("sched.current-tick", "getCurrentTick 每個 tick 剛好加一，同一個 tick 內不變", t -> {
            List<Integer> first = new ArrayList<>();
            List<Integer> second = new ArrayList<>();
            CompletableFuture<Void> done = new CompletableFuture<>();
            t.run(() -> {
                scheduler().runTaskTimer(t.plugin, task -> {
                    first.add(Ctx.tick());
                    if (first.size() == 60) {
                        task.cancel();
                    }
                }, 1, 1);
                scheduler().runTaskTimer(t.plugin, task -> {
                    second.add(Ctx.tick());
                    if (second.size() == 60) {
                        task.cancel();
                        done.complete(null);
                    }
                }, 1, 1);
            });
            t.await(done);
            int wrong = 0;
            for (int i = 1; i < first.size(); i++) {
                if (first.get(i) - first.get(i - 1) != 1) {
                    wrong++;
                }
            }
            t.put("wrong_steps", wrong);
            t.put("same_in_both", first.equals(second));
        });

        c.heavy("sched.current-tick-in-events", "八個地點的事件讀到的 getCurrentTick 都不會倒退，而且和同步工作一致", t -> {
            int[] last = {0};
            AtomicInteger back = new AtomicInteger();
            AtomicInteger ahead = new AtomicInteger();
            int[] fromTask = {t.main(Ctx::tick)};
            BukkitTask task = t.main(() -> scheduler().runTaskTimer(t.plugin, () -> fromTask[0] = Ctx.tick(), 0, 1));
            t.cleanup(task::cancel);
            t.ticks(2);
            Storm.run(t, 3000, site -> {
                int now = Ctx.tick();
                if (now < last[0]) {
                    back.incrementAndGet();
                }
                last[0] = now;
                // 同步工作在世界 tick 之前執行，事件看到的一定是同一個 tick 剛記下的值
                if (now != fromTask[0]) {
                    ahead.incrementAndGet();
                }
            });
            t.put("went_back", back.get());
            t.put("differs_from_task", ahead.get());
        });

        c.add("sched.disable-plugin", "停用外掛後同步與非同步計時器、延後工作都消失，而且不能再排", t -> {
            Plugin victim = Bukkit.getPluginManager().getPlugin("VictimTasks");
            Function<String, Object> victimApi = victim(victim);
            t.run(() -> victimApi.apply("tasks"));
            t.ticks(6);
            t.put("ran_before", (int) victimApi.apply("sync") >= 3 && (int) victimApi.apply("async") >= 1);
            int[] at = t.main(() -> {
                Bukkit.getPluginManager().disablePlugin(victim);
                return new int[] {(int) victimApi.apply("sync"), (int) victimApi.apply("async")};
            });
            t.put("enabled", victim.isEnabled());
            t.put("pending", t.main(() -> scheduler().getPendingTasks().stream().filter(x -> x.getOwner() == victim).count()));
            t.ticks(20);
            t.put("extra_sync", (int) victimApi.apply("sync") - at[0]);
            t.inv("async_stopped", (int) victimApi.apply("async") - at[1] <= 1);
            t.put("later", victimApi.apply("later"));
            t.put("schedule_after", t.main(() -> Ctx.thrown(() -> scheduler().runTask(victim, () -> { }))));
            t.put("log", victimApi.apply("log"));
        });

        c.add("sched.query-state", "isQueued、isCurrentlyRunning 與 getPendingTasks", t -> {
            List<String> log = t.trace();
            t.run(() -> {
                int[] number = {0};
                number[0] = scheduler().runTaskLater(t.plugin, () -> log.add("inside running=" + scheduler().isCurrentlyRunning(number[0])
                    + " queued=" + scheduler().isQueued(number[0])), 3).getTaskId();
                log.add("before running=" + scheduler().isCurrentlyRunning(number[0]) + " queued=" + scheduler().isQueued(number[0])
                    + " pending=" + scheduler().getPendingTasks().stream().anyMatch(x -> x.getTaskId() == number[0] && x.isSync()));
                scheduler().runTaskLater(t.plugin, () -> log.add("after running=" + scheduler().isCurrentlyRunning(number[0])
                    + " queued=" + scheduler().isQueued(number[0])), 5);
            });
            t.ticks(8);
            t.put("log", log);
        });

        c.add("sched.async-then-sync", "非同步讀資料、回到同步套用、再轉非同步的常見寫法", t -> {
            List<String> log = t.trace();
            CompletableFuture<Void> done = new CompletableFuture<>();
            t.run(() -> {
                log.add("1 " + Bukkit.isPrimaryThread());
                scheduler().runTaskAsynchronously(t.plugin, () -> {
                    log.add("2 " + Bukkit.isPrimaryThread());
                    scheduler().runTask(t.plugin, () -> {
                        log.add("3 " + Bukkit.isPrimaryThread());
                        scheduler().runTaskLaterAsynchronously(t.plugin, () -> {
                            log.add("4 " + Bukkit.isPrimaryThread());
                            done.complete(null);
                        }, 2);
                    });
                });
            });
            t.await(done);
            t.put("log", log);
        });

        c.add("sched.exception-in-timer", "計時器丟出例外後仍會繼續執行，也不影響別的工作", t -> {
            AtomicInteger runs = new AtomicInteger();
            AtomicInteger other = new AtomicInteger();
            t.run(() -> {
                scheduler().runTaskTimer(t.plugin, task -> {
                    if (runs.incrementAndGet() == 5) {
                        task.cancel();
                    }
                    if (runs.get() == 2) {
                        throw new IllegalStateException("測試用的例外");
                    }
                }, 1, 1);
                scheduler().runTaskTimer(t.plugin, task -> {
                    if (other.incrementAndGet() == 5) {
                        task.cancel();
                    }
                }, 1, 1);
            });
            t.ticks(12);
            t.put("runs", runs.get());
            t.put("other", other.get());
        });

        c.add("sched.nested-run-task", "工作內再排 runTask 的執行 tick", t -> {
            List<Integer> at = new ArrayList<>();
            CompletableFuture<Void> done = new CompletableFuture<>();
            t.run(() -> nested(t, at, Ctx.tick(), done));
            t.await(done);
            t.put("ticks", at);
        });

        c.add("sched.run-task-from-event", "在八個地點的事件內呼叫 runTask，全部在主執行緒依登記順序執行", t -> {
            List<Integer> registered = new ArrayList<>();
            List<Integer> executed = new ArrayList<>();
            AtomicInteger next = new AtomicInteger();
            AtomicInteger offThread = new AtomicInteger();
            Storm.run(t, 500, site -> {
                int n = next.getAndIncrement();
                registered.add(n);
                scheduler().runTask(t.plugin, () -> {
                    executed.add(n);
                    if (!Bukkit.isPrimaryThread()) {
                        offThread.incrementAndGet();
                    }
                });
            });
            t.ticks(5);
            t.put("missing", registered.size() - executed.size());
            t.put("same_order", registered.equals(executed));
            t.put("off_thread", offThread.get());
        });

        c.add("sched.legacy-methods", "scheduleSyncDelayedTask、scheduleSyncRepeatingTask、cancelTask 等舊方法", t -> {
            AtomicInteger delayed = new AtomicInteger();
            AtomicInteger repeating = new AtomicInteger();
            int[] ids = t.main(() -> new int[] {
                scheduler().scheduleSyncDelayedTask(t.plugin, () -> delayed.incrementAndGet()),
                scheduler().scheduleSyncDelayedTask(t.plugin, () -> delayed.incrementAndGet(), 3),
                scheduler().scheduleSyncRepeatingTask(t.plugin, () -> repeating.incrementAndGet(), 0, 2)});
            t.ticks(8);
            t.run(() -> scheduler().cancelTask(ids[2]));
            int seen = repeating.get();
            t.ticks(6);
            t.put("valid_ids", ids[0] > 0 && ids[1] > ids[0] && ids[2] > ids[1]);
            t.put("delayed", delayed.get());
            t.inv("repeated", seen >= 3 && seen <= 6);
            t.put("extra", repeating.get() - seen);
        });

        c.add("sched.async-timer", "runTaskTimerAsynchronously 不在主執行緒，取消後停止", t -> {
            AtomicInteger runs = new AtomicInteger();
            AtomicInteger primary = new AtomicInteger();
            BukkitTask task = scheduler().runTaskTimerAsynchronously(t.plugin, () -> {
                runs.incrementAndGet();
                if (Bukkit.isPrimaryThread()) {
                    primary.incrementAndGet();
                }
            }, 1, 2);
            t.put("sync", task.isSync());
            boolean enough = t.until(100, () -> runs.get() >= 5);
            task.cancel();
            t.ticks(3);
            int seen = runs.get();
            t.ticks(10);
            t.put("enough", enough);
            t.put("on_primary", primary.get());
            t.put("extra", runs.get() - seen);
        });

        c.add("sched.thread-local", "把 ThreadLocal 當成全域變數：同步工作寫入，事件與指令讀得到", t -> {
            ThreadLocal<String> local = new ThreadLocal<>();
            t.run(() -> local.set("shared"));
            t.put("task", t.main(local::get));
            List<String> events = new ArrayList<>();
            for (int site = 0; site < Ctx.sites(); site++) {
                events.add(String.valueOf(t.inEvent(site, local::get)));
            }
            t.put("events", events);
            t.run(local::remove);
        });
    }

    private static void nested(Ctx t, List<Integer> at, int start, CompletableFuture<Void> done) {
        at.add(Ctx.tick() - start);
        if (at.size() == 5) {
            done.complete(null);
        } else {
            scheduler().runTask(t.plugin, () -> nested(t, at, start, done));
        }
    }

    @SuppressWarnings("unchecked")
    static Function<String, Object> victim(Plugin plugin) {
        return (Function<String, Object>) plugin;
    }
}
