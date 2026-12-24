package lightcone.compat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import lightcone.compat.Events.Other;
import lightcone.compat.helper.Bank;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/**
 * 共享狀態。八個地點的事件同時使用同一份沒有同步的資料，寫法和一般外掛相同。
 * 計數一律另外用 AtomicInteger 記一份當作對照。
 */
final class SharedCases {
    private static final int MANY = 3000;

    private SharedCases() {
    }

    private static int random(int bound) {
        return ThreadLocalRandom.current().nextInt(bound);
    }

    static void add(Catalog c) {
        c.heavy("shared.hashmap-counter", "多個地點同時累加同一個 HashMap，不會少算", t -> {
            Map<Integer, Integer> map = new HashMap<>();
            Storm storm = Storm.run(t, MANY, site -> {
                int key = random(16);
                Integer old = map.get(key);
                Storm.pause(20_000);
                map.put(key, old == null ? 1 : old + 1);
            });
            t.put("lost", storm.done.get() - map.values().stream().mapToInt(x -> x).sum());
        });

        c.heavy("shared.hashmap-growth", "多個地點同時放入不同的鍵，擴容後沒有遺失", t -> {
            Map<Integer, Integer> map = new HashMap<>();
            AtomicInteger next = new AtomicInteger();
            Storm storm = Storm.run(t, MANY, site -> {
                for (int i = 0; i < 20; i++) {
                    int n = next.getAndIncrement();
                    map.put(n, n);
                }
            });
            t.put("lost", storm.done.get() * 20 - map.size());
            int missing = 0;
            for (int i = 0; i < next.get(); i++) {
                missing += map.containsKey(i) ? 0 : 1;
            }
            t.put("missing", missing);
        });

        c.heavy("shared.economy-transfer", "經濟轉帳：先查餘額再扣款入帳，總額守恆而且沒有負數", t -> {
            Bank bank = new Bank(10_000);
            String[] names = new String[20];
            for (int i = 0; i < names.length; i++) {
                names[i] = "acc" + i;
                bank.open(names[i], 100);
            }
            AtomicInteger done = new AtomicInteger();
            Storm.run(t, MANY, site -> {
                if (bank.transfer(names[random(names.length)], names[random(names.length)], 1 + random(60))) {
                    done.incrementAndGet();
                }
            });
            t.put("total", bank.total());
            t.put("negative", bank.lowest() < 0);
            t.inv("enough_transfers", done.get() > MANY / 5);
        });

        c.heavy("shared.two-plugins-one-service", "兩個外掛的監聽者同時使用同一個服務，總額守恆", t -> {
            Bank bank = new Bank(8_000);
            String[] names = new String[10];
            for (int i = 0; i < names.length; i++) {
                names[i] = "acc" + i;
                bank.open(names[i], 200);
            }
            int before = t.plugin.helper().transfers.get();
            t.run(() -> t.plugin.helper().work(bank, names));
            try {
                Storm.run(t, MANY, site -> bank.transfer(names[random(names.length)], names[random(names.length)], 1 + random(30)));
            } finally {
                t.plugin.helper().work(null, null);
            }
            t.ticks(2);
            t.put("total", bank.total());
            t.put("negative", bank.lowest() < 0);
            t.inv("other_plugin_worked", t.plugin.helper().transfers.get() - before > MANY / 5);
        });

        c.heavy("shared.pay-with-event", "轉帳中途觸發另一個事件，事件看到的一定是剛好一筆進行中的交易", t -> {
            Map<String, Integer> money = new HashMap<>();
            for (int i = 0; i < 8; i++) {
                money.put("p" + i, 1000);
            }
            int[] pending = {0};
            AtomicInteger wrong = new AtomicInteger();
            t.on(Other.class, e -> {
                int sum = 0;
                for (int value : money.values()) {
                    sum += value;
                }
                if (sum + pending[0] != 8000) {
                    wrong.incrementAndGet();
                }
            });
            Storm.run(t, MANY, site -> {
                String from = "p" + random(8);
                String to = "p" + random(8);
                int amount = 1 + random(20);
                if (money.get(from) < amount) {
                    return;
                }
                money.put(from, money.get(from) - amount);
                pending[0] = amount;
                Storm.pause(10_000);
                new Other(new ArrayList<>()).callEvent();
                pending[0] = 0;
                money.put(to, money.get(to) + amount);
            });
            t.put("wrong_view", wrong.get());
            t.put("total", money.values().stream().mapToInt(x -> x).sum());
        });

        c.heavy("shared.claim-once", "先查 contains 再 add：每個獎勵只會發一次", t -> {
            Set<Integer> claimed = new HashSet<>();
            Map<Integer, AtomicInteger> granted = new java.util.concurrent.ConcurrentHashMap<>();
            AtomicInteger attempts = new AtomicInteger();
            Storm.run(t, MANY, site -> {
                int reward = attempts.getAndIncrement() / 8;
                if (!claimed.contains(reward)) {
                    Storm.pause(20_000);
                    claimed.add(reward);
                    granted.computeIfAbsent(reward, x -> new AtomicInteger()).incrementAndGet();
                }
            });
            t.put("granted_twice", granted.values().stream().filter(x -> x.get() != 1).count());
            t.put("missing", (attempts.get() + 7) / 8 - granted.size());
        });

        c.heavy("shared.cooldown", "以 getCurrentTick 記錄冷卻時間，十個 tick 內不會再次放行", t -> {
            Map<Integer, Integer> last = new HashMap<>();
            Map<Integer, List<Integer>> grants = new java.util.concurrent.ConcurrentHashMap<>();
            Storm.run(t, MANY, 80, site -> {
                int key = random(4);
                int now = Ctx.tick();
                Integer before = last.get(key);
                if (before == null || now - before >= 10) {
                    Storm.pause(20_000);
                    last.put(key, now);
                    grants.computeIfAbsent(key, x -> java.util.Collections.synchronizedList(new ArrayList<>())).add(now);
                }
            });
            int tooSoon = 0;
            int total = 0;
            for (List<Integer> times : grants.values()) {
                total += times.size();
                for (int i = 1; i < times.size(); i++) {
                    if (times.get(i) - times.get(i - 1) < 10) {
                        tooSoon++;
                    }
                }
            }
            t.put("too_soon", tooSoon);
            t.inv("enough_grants", total >= 16);
        });

        c.heavy("shared.per-tick-limit", "每 tick 最多三次的限制是全伺服器共用", t -> {
            int[] state = {-1, 0};
            Map<Integer, AtomicInteger> perTick = new java.util.concurrent.ConcurrentHashMap<>();
            Storm.run(t, MANY, site -> {
                int now = Ctx.tick();
                if (state[0] != now) {
                    state[0] = now;
                    state[1] = 0;
                }
                if (state[1] < 3) {
                    Storm.pause(10_000);
                    state[1]++;
                    perTick.computeIfAbsent(now, x -> new AtomicInteger()).incrementAndGet();
                }
            });
            t.put("over_limit", perTick.values().stream().filter(x -> x.get() > 3).count());
            t.inv("limit_reached", perTick.values().stream().anyMatch(x -> x.get() == 3));
        });

        c.heavy("shared.arraylist-append", "多個地點同時加到同一個 ArrayList，不會遺失或出現 null", t -> {
            List<Integer> list = new ArrayList<>();
            Storm storm = Storm.run(t, MANY, site -> {
                for (int i = 0; i < 10; i++) {
                    list.add(site);
                }
            });
            t.put("lost", storm.done.get() * 10 - list.size());
            t.put("nulls", list.stream().filter(java.util.Objects::isNull).count());
        });

        c.heavy("shared.iterate-while-modify", "一個地點走訪集合時另一個地點修改，不會發生 ConcurrentModificationException", t -> {
            Map<Integer, Integer> map = new HashMap<>();
            for (int i = 0; i < 200; i++) {
                map.put(i, i);
            }
            Storm.run(t, MANY, site -> {
                if (site % 2 == 0) {
                    int sum = 0;
                    for (int value : map.values()) {
                        sum += value;
                    }
                    Storm.pause(sum == 0 ? 1000 : 2000);
                } else {
                    int key = 200 + random(400);
                    if (map.remove(key) == null) {
                        map.put(key, key);
                    }
                }
            });
        });

        c.heavy("shared.lru-cache", "LinkedHashMap 當作有上限的快取，大小與內容一致", t -> {
            Map<Integer, String> cache = new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Integer, String> eldest) {
                    return size() > 50;
                }
            };
            AtomicInteger wrong = new AtomicInteger();
            Storm.run(t, MANY, site -> {
                for (int i = 0; i < 5; i++) {
                    int key = random(200);
                    String value = cache.get(key);
                    if (value == null) {
                        cache.put(key, "v" + key);
                    } else if (!value.equals("v" + key)) {
                        wrong.incrementAndGet();
                    }
                }
            });
            int iterated = 0;
            for (Integer ignored : cache.keySet()) {
                iterated++;
                if (iterated > 1000) {
                    break;
                }
            }
            t.put("size", cache.size());
            t.put("iterated", iterated);
            t.put("wrong_value", wrong.get());
        });

        c.heavy("shared.single-thread-illusion", "事件、同步工作、玩家移動、指令全部互斥，任何時刻只有一段外掛程式碼在執行", t -> {
            Storm.Gauge gauge = new Storm.Gauge();
            AtomicInteger fromTask = new AtomicInteger();
            AtomicInteger fromMove = new AtomicInteger();
            AtomicInteger fromCommand = new AtomicInteger();
            t.on(PlayerMoveEvent.class, e -> gauge.with(() -> {
                fromMove.incrementAndGet();
                Storm.pause(200_000);
            }));
            t.plugin.hook("compatact", (sender, label, args) -> {
                gauge.with(() -> {
                    fromCommand.incrementAndGet();
                    Storm.pause(200_000);
                });
                return true;
            });
            BukkitTask task = t.main(() -> Bukkit.getScheduler().runTaskTimer(t.plugin, () -> {
                gauge.with(() -> {
                    fromTask.incrementAndGet();
                    Storm.pause(1_000_000);
                });
                if (fromTask.get() % 5 == 0) {
                    if (t.plugin.canNudge()) {
                        for (Player player : Ctx.bots()) {
                            t.plugin.nudge(player);
                        }
                    }
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "compatact");
                }
            }, 1, 1));
            t.cleanup(task::cancel);
            Storm.run(t, MANY, 60, site -> gauge.with(() -> Storm.pause(20_000)));
            task.cancel();
            t.ticks(3);
            t.put("overlaps", gauge.overlaps.get());
            t.inv("tasks", fromTask.get() >= 30);
            t.inv("moves", fromMove.get() >= 60);
            t.inv("commands", fromCommand.get() >= 5);
        });

        c.heavy("shared.atomic-across-remote-read", "處理函式中途讀取別的地點的方塊，前後仍是同一段不可分割的操作", t -> {
            int[] counter = {0};
            Storm storm = Storm.run(t, 400, site -> {
                int old = counter[0];
                Ctx.site((site + 3) % Ctx.sites()).add(0, -1, 0).getBlock().getType();
                Storm.pause(10_000);
                counter[0] = old + 1;
            });
            t.put("lost", storm.done.get() - counter[0]);
        });

        c.heavy("shared.virtual-inventory", "多個地點同時在兩個虛擬物品欄之間搬物品，總數守恆", t -> {
            Inventory[] boxes = t.main(() -> new Inventory[] {Bukkit.createInventory(null, 54), Bukkit.createInventory(null, 54)});
            t.run(() -> {
                for (int i = 0; i < 20; i++) {
                    boxes[i % 2].addItem(new ItemStack(Material.DIAMOND, 64));
                }
            });
            Storm.run(t, MANY, site -> {
                Inventory from = boxes[random(2)];
                Inventory to = from == boxes[0] ? boxes[1] : boxes[0];
                int wanted = 1 + random(40);
                int missing = from.removeItem(new ItemStack(Material.DIAMOND, wanted)).values().stream().mapToInt(ItemStack::getAmount).sum();
                if (wanted > missing) {
                    to.addItem(new ItemStack(Material.DIAMOND, wanted - missing)).values().forEach(from::addItem);
                }
            });
            int total = 0;
            for (Inventory box : boxes) {
                for (ItemStack item : box.getContents()) {
                    total += item == null ? 0 : item.getAmount();
                }
            }
            t.put("total", total);
        });

        c.heavy("shared.scoreboard-score", "多個地點同時把同一個計分板分數加一", t -> {
            Score score = t.main(() -> {
                Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
                Objective objective = board.registerNewObjective("kills", Criteria.DUMMY, net.kyori.adventure.text.Component.text("kills"));
                return objective.getScore("total");
            });
            Storm storm = Storm.run(t, MANY, site -> {
                int old = score.getScore();
                Storm.pause(10_000);
                score.setScore(old + 1);
            });
            t.put("lost", storm.done.get() - t.main(score::getScore));
        });

        c.heavy("shared.config-statistics", "多個地點同時更新同一份 YamlConfiguration 的統計值", t -> {
            YamlConfiguration config = new YamlConfiguration();
            Storm storm = Storm.run(t, MANY, site -> {
                String path = "stats.site" + site + ".k" + random(5);
                int old = config.getInt(path);
                Storm.pause(5_000);
                config.set(path, old + 1);
                config.set("total", config.getInt("total") + 1);
            });
            int sum = 0;
            YamlConfiguration copy = new YamlConfiguration();
            copy.loadFromString(config.saveToString());
            for (String site : copy.getConfigurationSection("stats").getKeys(false)) {
                for (String key : copy.getConfigurationSection("stats." + site).getKeys(false)) {
                    sum += copy.getInt("stats." + site + "." + key);
                }
            }
            t.put("lost", storm.done.get() - sum);
            t.put("lost_total", storm.done.get() - copy.getInt("total"));
        });
    }
}
