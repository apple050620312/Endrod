package lightcone.compat;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import lightcone.compat.Events.Async;
import lightcone.compat.Events.Other;
import lightcone.compat.Events.Probe;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;

/** 事件。 */
final class EventCases {
    private EventCases() {
    }

    /** 用註解註冊的監聽者，刻意不依優先順序宣告。 */
    static final class Annotated implements Listener {
        private final String tag;

        Annotated(String tag) {
            this.tag = tag;
        }

        private void add(Probe event, String name) {
            if (event.tag.equals(tag)) {
                event.trace.add(name);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void monitor(Probe event) {
            add(event, "MONITOR");
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void highest(Probe event) {
            add(event, "HIGHEST");
        }

        @EventHandler
        public void normal(Probe event) {
            add(event, "NORMAL");
        }

        @EventHandler(priority = EventPriority.LOWEST)
        public void lowest(Probe event) {
            add(event, "LOWEST");
        }

        @EventHandler(priority = EventPriority.HIGH)
        public void high(Probe event) {
            add(event, "HIGH");
        }

        @EventHandler(priority = EventPriority.LOW)
        public void low(Probe event) {
            add(event, "LOW");
        }
    }

    private static List<String> fire(Ctx t) throws Exception {
        return t.main(() -> {
            Probe event = new Probe(t.id);
            Bukkit.getPluginManager().callEvent(event);
            return event.trace;
        });
    }

    static void add(Catalog c) {
        c.add("event.priority-order", "六種優先順序由 LOWEST 執行到 MONITOR", t -> {
            Annotated listener = new Annotated(t.id);
            t.run(() -> Bukkit.getPluginManager().registerEvents(listener, t.plugin));
            t.track(listener);
            t.put("order", fire(t));
            t.put("in_event", t.inEvent(5, () -> {
                Probe event = new Probe(t.id);
                event.callEvent();
                return event.trace;
            }));
        });

        c.add("event.same-priority-order", "相同優先順序依註冊順序執行", t -> {
            for (String name : List.of("c", "a", "d", "b")) {
                t.on(Probe.class, e -> e.trace.add(name));
            }
            t.put("order", fire(t));
        });

        c.add("event.cancel-and-ignore", "取消後 ignoreCancelled 的監聽者被跳過，取消狀態被撤回後恢復", t -> {
            t.on(Probe.class, EventPriority.LOWEST, false, e -> {
                e.trace.add("cancel");
                e.setCancelled(true);
            });
            t.on(Probe.class, EventPriority.LOW, true, e -> e.trace.add("ignored-low"));
            t.on(Probe.class, EventPriority.NORMAL, false, e -> e.trace.add("sees " + e.isCancelled()));
            t.on(Probe.class, EventPriority.HIGH, false, e -> {
                e.trace.add("restore");
                e.setCancelled(false);
            });
            t.on(Probe.class, EventPriority.HIGHEST, true, e -> e.trace.add("highest"));
            t.on(Probe.class, EventPriority.MONITOR, true, e -> e.trace.add("monitor " + e.isCancelled()));
            t.put("order", fire(t));
            t.put("call_event_result", t.main(() -> new Probe(t.id).callEvent()));
        });

        c.add("event.nested", "處理函式內再觸發其他事件，巢狀事件立刻執行完才回來", t -> {
            t.on(Probe.class, EventPriority.LOW, false, e -> {
                e.trace.add("outer-low");
                Bukkit.getPluginManager().callEvent(new Other(e.trace));
                e.trace.add("outer-low-end");
            });
            t.on(Probe.class, EventPriority.HIGH, false, e -> e.trace.add("outer-high"));
            t.on(Other.class, EventPriority.LOW, false, e -> e.trace.add("inner-low"));
            t.on(Other.class, EventPriority.HIGH, false, e -> e.trace.add("inner-high"));
            t.put("order", fire(t));
        });

        c.add("event.recursive", "處理函式內再觸發同一種事件", t -> {
            t.on(Probe.class, EventPriority.NORMAL, false, e -> {
                e.trace.add("in" + e.value);
                if (e.value < 3) {
                    Probe next = new Probe(t.id);
                    next.value = e.value + 1;
                    next.callEvent();
                    e.trace.addAll(next.trace);
                }
                e.trace.add("out" + e.value);
            });
            t.on(Probe.class, EventPriority.HIGH, false, e -> e.trace.add("high" + e.value));
            t.put("order", fire(t));
        });

        c.add("event.handler-exception", "處理函式丟例外時其他監聽者照常執行，呼叫端不受影響", t -> {
            t.on(Probe.class, EventPriority.LOW, false, e -> {
                e.trace.add("throwing");
                throw new IllegalStateException("測試用的例外");
            });
            t.on(Probe.class, EventPriority.HIGH, false, e -> e.trace.add("after"));
            t.put("order", fire(t));
            t.put("thrown", t.main(() -> Ctx.thrown(() -> new Probe(t.id).callEvent())));
        });

        c.add("event.custom-result", "呼叫端在 callEvent 後立刻讀到處理函式改過的值", t -> {
            t.on(Probe.class, EventPriority.LOW, false, e -> e.value += 5);
            t.on(Probe.class, EventPriority.HIGH, false, e -> e.value *= 3);
            t.put("value", t.inEvent(2, () -> {
                Probe event = new Probe(t.id);
                event.value = 2;
                event.callEvent();
                return event.value;
            }));
        });

        c.add("event.register-during-event", "處理函式內註冊新的監聽者，從下一次事件開始生效", t -> {
            boolean[] added = {false};
            t.on(Probe.class, EventPriority.LOW, false, e -> {
                e.trace.add("first");
                if (!added[0]) {
                    added[0] = true;
                    t.on(Probe.class, EventPriority.HIGH, false, x -> x.trace.add("late"));
                }
            });
            t.put("orders", List.of(fire(t), fire(t)));
        });

        c.add("event.unregister-during-event", "處理函式內取消註冊後面的監聽者與自己", t -> {
            Listener[] target = new Listener[2];
            target[0] = t.on(Probe.class, EventPriority.LOW, false, e -> {
                e.trace.add("first");
                HandlerList.unregisterAll(target[1]);
                HandlerList.unregisterAll(target[0]);
            });
            target[1] = t.on(Probe.class, EventPriority.HIGH, false, e -> e.trace.add("second"));
            t.on(Probe.class, EventPriority.HIGHEST, false, e -> e.trace.add("third"));
            t.put("orders", List.of(fire(t), fire(t)));
        });

        c.add("event.async-event", "非同步事件在呼叫它的執行緒上執行", t -> {
            t.on(Async.class, e -> {
                e.handledOn = Thread.currentThread();
                e.primary = Bukkit.isPrimaryThread();
            });
            t.put("result", t.async(() -> {
                Async event = new Async();
                event.callEvent();
                return List.of(event.isAsynchronous(), event.handledOn == Thread.currentThread(), event.primary);
            }));
        });

        c.add("event.wrong-thread", "在主執行緒觸發非同步事件、在其他執行緒觸發同步事件", t -> {
            AtomicInteger handled = new AtomicInteger();
            t.on(Async.class, e -> handled.incrementAndGet());
            t.on(Probe.class, e -> handled.incrementAndGet());
            t.put("async_on_main", t.main(() -> Ctx.thrown(() -> new Async().callEvent())));
            t.put("sync_on_async", t.async(() -> Ctx.thrown(() -> new Probe(t.id).callEvent())));
            t.put("handled", handled.get());
        });

        c.add("event.block-break", "Player.breakBlock 觸發 BlockBreakEvent，取消後方塊還在", t -> {
            Player player = Ctx.bot(0, 0);
            Block target = t.temp0(0, Material.STONE);
            boolean[] cancel = {true};
            List<String> seen = t.trace();
            t.on(BlockBreakEvent.class, e -> {
                if (e.getBlock().equals(target)) {
                    seen.add(e.getPlayer().getName() + " " + e.getBlock().getType() + " primary=" + Bukkit.isPrimaryThread());
                    e.setCancelled(cancel[0]);
                }
            });
            t.put("cancelled", t.main(() -> player.breakBlock(target) + " " + target.getType()));
            cancel[0] = false;
            t.put("allowed", t.main(() -> player.breakBlock(target) + " " + target.getType()));
            t.put("seen", seen);
        });

        c.add("event.water-flow", "取消自然發生的水流事件，水不會流出去", t -> {
            Block source = t.main(() -> t.block(3, 2, 0, 2));
            AtomicInteger cancelled = new AtomicInteger();
            AtomicInteger offThread = new AtomicInteger();
            Listener blocker = t.on(BlockFromToEvent.class, e -> {
                if (e.getBlock().getLocation().distanceSquared(source.getLocation()) < 100) {
                    cancelled.incrementAndGet();
                    e.setCancelled(true);
                    if (!Bukkit.isPrimaryThread()) {
                        offThread.incrementAndGet();
                    }
                }
            });
            t.cleanup(() -> {
                for (int dx = -9; dx <= 9; dx++) {
                    for (int dz = -9; dz <= 9; dz++) {
                        Block block = source.getRelative(dx, 0, dz);
                        if (block.getType() == Material.WATER) {
                            block.setType(Material.AIR, false);
                        }
                    }
                }
            });
            t.run(() -> source.setType(Material.WATER));
            t.ticks(20);
            t.put("blocked", t.main(() -> source.getRelative(BlockFace.EAST).getType()));
            t.put("events", cancelled.get());
            t.put("off_thread", offThread.get());
            t.run(() -> {
                HandlerList.unregisterAll(blocker);
                source.setType(Material.AIR);
                source.setType(Material.WATER);
            });
            t.ticks(12);
            t.put("flowed", t.main(() -> source.getRelative(BlockFace.EAST).getType()));
        });

        c.add("event.creature-spawn-cancel", "取消 CreatureSpawnEvent 後實體不存在", t -> {
            boolean[] cancel = {true};
            List<String> reasons = t.trace();
            t.on(CreatureSpawnEvent.class, e -> {
                if (e.getEntity() instanceof Cow) {
                    reasons.add(e.getSpawnReason().name());
                    e.setCancelled(cancel[0]);
                }
            });
            t.put("cancelled", t.main(() -> {
                Location at = t.spot(1);
                Cow cow = at.getWorld().spawn(at, Cow.class);
                return cow.isValid() + " " + at.getNearbyEntitiesByType(Cow.class, 3).size() + " " + (Bukkit.getEntity(cow.getUniqueId()) != null);
            }));
            cancel[0] = false;
            t.put("allowed", t.main(() -> {
                Location at = t.spot(1);
                Cow cow = at.getWorld().spawn(at, Cow.class);
                String result = cow.isValid() + " " + at.getNearbyEntitiesByType(Cow.class, 3).size() + " " + (Bukkit.getEntity(cow.getUniqueId()) == cow);
                cow.remove();
                return result;
            }));
            t.put("reasons", reasons);
        });

        c.add("event.damage-modify", "修改與取消傷害事件，呼叫後立刻讀到血量", t -> {
            List<String> seen = t.trace();
            t.on(EntityDamageEvent.class, e -> {
                if (e.getEntity().getScoreboardTags().contains(t.tag())) {
                    seen.add(e.getCause() + " " + e.getDamage());
                    if (e.getDamage() == 4) {
                        e.setDamage(1);
                    } else if (e.getDamage() == 5) {
                        e.setCancelled(true);
                    }
                }
            });
            t.put("health", t.main(() -> {
                Cow cow = t.still(t.spot(6), Cow.class);
                List<Double> health = new ArrayList<>();
                health.add(cow.getHealth());
                for (double damage : new double[] {4, 5, 3}) {
                    cow.setNoDamageTicks(0);
                    cow.damage(damage);
                    health.add(cow.getHealth());
                }
                cow.remove();
                return health;
            }));
            t.put("seen", seen);
        });

        c.add("event.death-drops", "死亡事件改掉掉落物，地上只有改過的物品", t -> {
            AtomicInteger deaths = new AtomicInteger();
            t.on(EntityDeathEvent.class, e -> {
                if (e.getEntity().getScoreboardTags().contains(t.tag())) {
                    deaths.incrementAndGet();
                    e.getDrops().clear();
                    e.getDrops().add(new ItemStack(Material.DIAMOND, 3));
                    e.getDrops().add(new ItemStack(Material.GOLD_INGOT, 2));
                    e.setDroppedExp(0);
                }
            });
            t.cleanup(() -> t.sweep(t.spot(2), 4));
            t.put("dead", t.main(() -> {
                Cow cow = t.still(t.spot(2), Cow.class);
                cow.setHealth(0);
                return cow.isDead();
            }));
            t.ticks(3);
            t.put("items", t.main(() -> {
                List<String> items = new ArrayList<>();
                for (Item item : t.spot(2).getNearbyEntitiesByType(Item.class, 4)) {
                    items.add(item.getItemStack().getType() + "x" + item.getItemStack().getAmount());
                }
                items.sort(null);
                return items;
            }));
            t.put("deaths", deaths.get());
        });

        c.add("event.hopper-cancel", "取消漏斗搬運事件時物品留在原處，放行後全部搬完且數量不變", t -> {
            Block chest = t.block(4, 1, 1, 1);
            Block hopper = t.block(4, 1, 0, 1);
            boolean[] cancel = {true};
            AtomicInteger blocked = new AtomicInteger();
            t.on(InventoryMoveItemEvent.class, e -> {
                e.getItem();
                Location at = e.getDestination().getLocation();
                if (cancel[0] && at != null && at.getBlock().equals(hopper)) {
                    blocked.incrementAndGet();
                    e.setCancelled(true);
                }
            });
            t.run(() -> {
                Directional down = (Directional) Material.HOPPER.createBlockData();
                down.setFacing(BlockFace.DOWN);
                t.temp(hopper, Material.HOPPER).setBlockData(down);
                ((Chest) t.temp(chest, Material.CHEST).getState()).getInventory().addItem(new ItemStack(Material.IRON_INGOT, 5));
            });
            t.ticks(40);
            t.put("while_cancelled", t.main(() -> count(chest) + "/" + count(hopper)));
            t.inv("cancelled_some", blocked.get() >= 1);
            t.run(() -> cancel[0] = false);
            t.until(200, () -> count(hopper) == 5);
            t.put("after", t.main(() -> count(chest) + "/" + count(hopper)));
        });

        c.add("event.player-move", "玩家封包引起的 PlayerMoveEvent：來源、目的地與玩家目前位置", t -> {
            Player player = Ctx.bot(5, 0);
            List<Object> got = t.inMove(player, e -> List.of(e.getFrom().getYaw(), e.getTo().getYaw(), e.getFrom().distance(e.getTo()),
                e.getPlayer() == player, Ctx.at(player.getLocation()), e.hasChangedOrientation(), e.hasChangedPosition()));
            t.put("event", got);
        });

        c.heavy("event.no-interleave", "八個地點同時觸發巢狀事件，外層與內層不會被別的事件插隊", t -> {
            int[] depth = {0};
            AtomicInteger wrong = new AtomicInteger();
            t.on(Other.class, e -> {
                if (depth[0] != 1) {
                    wrong.incrementAndGet();
                }
                depth[0]++;
                Storm.pause(20_000);
                depth[0]--;
            });
            Storm.run(t, 3000, site -> {
                if (depth[0] != 0) {
                    wrong.incrementAndGet();
                }
                depth[0]++;
                Storm.pause(10_000);
                new Other(new ArrayList<>()).callEvent();
                Storm.pause(10_000);
                depth[0]--;
            });
            t.put("interleaved", wrong.get());
            t.put("final_depth", depth[0]);
        });

        c.add("event.chunk-load", "第一次產生的區塊觸發一次 ChunkLoadEvent", t -> {
            Location at = t.remote(0);
            List<String> seen = t.trace();
            t.on(ChunkLoadEvent.class, e -> {
                if (e.getChunk().getX() == at.getBlockX() >> 4 && e.getChunk().getZ() == at.getBlockZ() >> 4) {
                    seen.add("new=" + e.isNewChunk() + " primary=" + Bukkit.isPrimaryThread());
                }
            });
            t.put("during_call", t.main(() -> {
                at.getChunk();
                return seen.size();
            }));
            t.put("seen", seen);
        });

        c.add("event.item-spawn-cancel", "取消掉落物生成後世界上沒有這個物品", t -> {
            t.on(ItemSpawnEvent.class, e -> {
                if (e.getEntity().getItemStack().getType() == Material.NETHER_STAR) {
                    e.setCancelled(true);
                }
            });
            t.put("result", t.main(() -> {
                Location at = t.spot(7);
                Item star = at.getWorld().dropItem(at, new ItemStack(Material.NETHER_STAR));
                Item stick = at.getWorld().dropItem(at, new ItemStack(Material.STICK));
                String result = star.isValid() + " " + stick.isValid() + " " + at.getNearbyEntitiesByType(Item.class, 2).size();
                stick.remove();
                return result;
            }));
        });

        c.add("event.command-preprocess", "玩家輸入指令觸發的事件可以改寫內容或取消", t -> {
            Player player = Ctx.bot(1, 0);
            List<String> ran = t.trace();
            t.plugin.hook("compatecho", (sender, label, args) -> ran.add(sender.getName() + " " + String.join(",", args)));
            t.on(PlayerCommandPreprocessEvent.class, e -> {
                if (e.getMessage().endsWith("rewrite")) {
                    e.setMessage("/compatecho rewritten");
                } else if (e.getMessage().endsWith("stop")) {
                    e.setCancelled(true);
                }
            });
            t.run(() -> {
                player.chat("/compatecho plain");
                player.chat("/compatecho rewrite");
                player.chat("/compatecho stop");
            });
            t.ticks(5);
            t.put("ran", ran);
        });

        c.add("event.chat", "Player.chat 觸發聊天事件，內容可以改寫", t -> {
            Player player = Ctx.bot(2, 0);
            CompletableFuture<List<Object>> seen = new CompletableFuture<>();
            t.on(AsyncChatEvent.class, e -> {
                if (e.getPlayer() == player) {
                    e.setCancelled(true);
                    seen.complete(List.of(PlainTextComponentSerializer.plainText().serialize(e.message()), e.isAsynchronous() == !Bukkit.isPrimaryThread()));
                }
            });
            t.run(() -> player.chat("hello compat"));
            t.put("chat", t.await(seen));
        });

        c.add("event.explosion", "BlockExplodeEvent 清空清單後沒有方塊被破壞，放行後會破壞", t -> {
            Location at = t.main(() -> t.spot(6).add(3, 1, 3));
            boolean[] clear = {true};
            AtomicInteger events = new AtomicInteger();
            t.on(BlockExplodeEvent.class, e -> {
                if (e.getBlock().getLocation().distanceSquared(at) < 25) {
                    events.incrementAndGet();
                    if (clear[0]) {
                        e.blockList().clear();
                    }
                }
            });
            List<Block> ring = t.main(() -> {
                List<Block> blocks = new ArrayList<>();
                for (BlockFace face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
                    blocks.add(t.temp(at.getBlock().getRelative(face), Material.GLASS));
                }
                return blocks;
            });
            t.cleanup(() -> {
                t.sweep(at, 8);
                for (int dx = -6; dx <= 6; dx++) {
                    for (int dz = -6; dz <= 6; dz++) {
                        at.getBlock().getRelative(dx, -2, dz).setType(Material.GRASS_BLOCK, false);
                        at.getBlock().getRelative(dx, -3, dz).setType(Material.DIRT, false);
                        at.getBlock().getRelative(dx, -4, dz).setType(Material.DIRT, false);
                    }
                }
            });
            t.put("cleared", t.main(() -> at.getWorld().createExplosion(at, 3, false, true)
                + " " + ring.stream().filter(b -> b.getType() == Material.GLASS).count()));
            clear[0] = false;
            t.put("allowed", t.main(() -> at.getWorld().createExplosion(at, 3, false, true)
                + " " + ring.stream().filter(b -> b.getType() == Material.GLASS).count()));
            t.put("events", events.get());
        });

        c.add("event.handler-list", "HandlerList 查得到外掛的監聽者，取消註冊後立刻消失", t -> {
            Listener a = t.on(Probe.class, e -> { });
            Listener b = t.on(Probe.class, e -> { });
            List<Object> counts = new ArrayList<>();
            t.run(() -> {
                counts.add(Arrays.stream(Probe.getHandlerList().getRegisteredListeners()).filter(x -> x.getPlugin() == t.plugin).count());
                HandlerList.unregisterAll(a);
                counts.add(Arrays.stream(Probe.getHandlerList().getRegisteredListeners()).filter(x -> x.getPlugin() == t.plugin).count());
                Probe.getHandlerList().unregister(b);
                counts.add(Arrays.stream(Probe.getHandlerList().getRegisteredListeners()).filter(x -> x.getPlugin() == t.plugin).count());
            });
            t.put("counts", counts);
        });
    }

    static int count(Block box) {
        int sum = 0;
        for (ItemStack item : ((org.bukkit.block.Container) box.getState()).getInventory().getContents()) {
            sum += item == null ? 0 : item.getAmount();
        }
        return sum;
    }

    /** 半徑內掉落物的總數，合併與否不影響結果。 */
    static int dropped(Location at, double radius, Material type) {
        int sum = 0;
        for (Entity entity : at.getWorld().getNearbyEntities(at, radius, radius, radius)) {
            if (entity instanceof Item item && item.getItemStack().getType() == type) {
                sum += item.getItemStack().getAmount();
            }
        }
        return sum;
    }
}
