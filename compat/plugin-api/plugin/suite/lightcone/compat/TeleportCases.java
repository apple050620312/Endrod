package lightcone.compat;

import io.papermc.paper.entity.TeleportFlag;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.util.Vector;

/** 傳送。只移動編號 1 的模擬玩家，編號 0 留守讓地點保持運作。 */
final class TeleportCases {
    private TeleportCases() {
    }

    /** 傳送後同一行程式碼就讀到的狀態。 */
    private static String jump(Entity entity, Location to) {
        boolean returned = entity.teleport(to);
        return returned + " " + near(entity, to);
    }

    private static String near(Entity entity, Location to) {
        Location now = entity.getLocation();
        return now.getWorld() == to.getWorld() && now.distance(to) < 0.01 ? "there" : "elsewhere";
    }

    /** 傳送後原本的物件是否有效、依 UUID 查到的是不是它、附近找不找得到。 */
    private static String alive(Entity entity) {
        return "valid=" + entity.isValid() + " same=" + (Bukkit.getEntity(entity.getUniqueId()) == entity)
            + " near=" + entity.getLocation().getNearbyEntitiesByType(entity.getClass().asSubclass(Entity.class), 2).contains(entity);
    }

    /** 跨世界傳送：原版會不會換物件不是重點，但必須立刻查得到而且只有一個。 */
    private static String across(Entity entity, Location to) {
        boolean returned = entity.teleport(to);
        Entity now = Bukkit.getEntity(entity.getUniqueId());
        return returned + " found=" + (now != null) + " same=" + (now == entity) + " valid=" + entity.isValid()
            + (now == null ? "" : " " + near(now, to) + " count=" + to.getNearbyEntitiesByType(Cow.class, 2).size());
    }

    static World nether() {
        return Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.NETHER).findFirst().orElseThrow();
    }

    static void add(Catalog c) {
        c.add("tp.sync-in-task", "同步工作內 teleport() 到未載入的遠方，回傳值與下一行的 getLocation()", t -> {
            Player player = Ctx.bot(0, 1);
            Location to = t.remote(0);
            t.put("result", t.main(() -> jump(player, to) + " " + to.getChunk().isLoaded() + " " + player.getWorld().getName()));
            t.ticks(20);
            t.put("later", t.main(() -> near(player, to) + " " + player.isOnline()));
        });

        c.add("tp.self-in-move-event", "PlayerMoveEvent 內把自己傳到遠方，事件結束後仍留在新位置", t -> {
            Player player = Ctx.bot(1, 1);
            Location to = t.remote(0);
            t.put("result", t.inMove(player, e -> jump(player, to)));
            t.ticks(20);
            t.put("later", t.main(() -> near(player, to) + " " + player.isOnline()));
        });

        c.add("tp.other-in-event", "事件內把遠方的玩家傳到自己這裡，立刻在附近查得到", t -> {
            Player player = Ctx.bot(6, 1);
            Location to = t.main(() -> t.spot(2));
            t.put("result", t.inEvent(2, () -> jump(player, to) + " near=" + to.getNearbyPlayers(2).contains(player)
                + " gone=" + !Ctx.home(6, 1).getNearbyPlayers(2).contains(player)));
            t.ticks(20);
            t.put("later", t.main(() -> near(player, to) + " " + player.isOnline()));
        });

        c.add("tp.event-fields", "PlayerTeleportEvent 的來源、目的地與原因", t -> {
            Player player = Ctx.bot(2, 1);
            Location to = t.remote(0);
            List<String> seen = t.trace();
            t.on(PlayerTeleportEvent.class, e -> {
                if (e.getPlayer() == player) {
                    seen.add(e.getCause() + " from=" + near(player, e.getFrom()) + " to=" + (e.getTo().distance(to) < 0.01) + " primary=" + Bukkit.isPrimaryThread());
                }
            });
            t.run(() -> {
                player.teleport(to);
                player.teleport(to, TeleportCause.COMMAND);
            });
            t.put("seen", seen);
        });

        c.add("tp.event-cancel", "取消傳送事件：回傳 false，位置不變", t -> {
            Player player = Ctx.bot(3, 1);
            t.on(PlayerTeleportEvent.class, e -> e.setCancelled(e.getPlayer() == player));
            Location home = Ctx.home(3, 1);
            t.put("result", t.main(() -> player.teleport(t.remote(0)) + " " + near(player, home)));
            t.ticks(10);
            t.put("later", t.main(() -> near(player, home)));
        });

        c.add("tp.event-redirect", "傳送事件改掉目的地，呼叫後立刻在新的目的地", t -> {
            Player player = Ctx.bot(4, 1);
            Location other = t.remote(1);
            t.on(PlayerTeleportEvent.class, e -> {
                if (e.getPlayer() == player) {
                    e.setTo(other);
                }
            });
            t.put("result", t.main(() -> player.teleport(t.remote(0)) + " " + near(player, other)));
        });

        c.add("tp.move-event-set-to", "修改 PlayerMoveEvent 的目的地到遠方", t -> {
            Player player = Ctx.bot(5, 1);
            Location to = t.remote(0);
            List<String> causes = t.trace();
            t.on(PlayerTeleportEvent.class, e -> {
                if (e.getPlayer() == player && e.getCause() != TeleportCause.COMMAND && e.getCause() != TeleportCause.DISMOUNT) {
                    causes.add(e.getCause().name());
                }
            });
            t.inMove(player, e -> {
                e.setTo(to);
                return null;
            });
            t.ticks(20);
            t.put("arrived", t.main(() -> near(player, to)));
            t.put("causes", causes);
        });

        c.add("tp.move-event-cancel", "取消 PlayerMoveEvent 後玩家回到原本的位置與角度", t -> {
            Player player = Ctx.bot(6, 1);
            float from = t.inMove(player, e -> {
                e.setCancelled(true);
                return e.getFrom().getYaw();
            });
            t.ticks(20);
            t.put("yaw_kept", t.main(() -> Math.abs(player.getLocation().getYaw() - from) < 0.5));
            t.put("place", t.main(() -> near(player, Ctx.home(6, 1))));
        });

        c.add("tp.death-and-respawn", "死亡後由客戶端要求重生，重生事件把位置改到遠方", t -> {
            Player player = Ctx.bot(7, 1);
            Location to = t.remote(0);
            List<String> log = t.trace();
            t.on(PlayerDeathEvent.class, e -> {
                if (e.getEntity() == player) {
                    log.add("death primary=" + Bukkit.isPrimaryThread() + " dead=" + player.isDead());
                }
            });
            t.on(PlayerRespawnEvent.class, e -> {
                if (e.getPlayer() == player) {
                    log.add("respawn primary=" + Bukkit.isPrimaryThread());
                    e.setRespawnLocation(to);
                }
            });
            t.put("dead", t.main(() -> {
                player.setHealth(0);
                return player.isDead();
            }));
            t.put("respawned", t.until(200, () -> !player.isDead()));
            t.ticks(5);
            t.put("place", t.main(() -> near(player, to) + " health=" + player.getHealth() + " same=" + (Bukkit.getPlayerExact(player.getName()) == player)));
            t.put("log", log);
        });

        c.add("tp.respawn-now", "外掛呼叫 spigot().respawn()，下一行就已經在重生點", t -> {
            Player player = Ctx.bot(0, 1);
            Location to = t.remote(0);
            t.on(PlayerRespawnEvent.class, e -> {
                if (e.getPlayer() == player) {
                    e.setRespawnLocation(to);
                }
            });
            t.put("result", t.main(() -> {
                player.setHealth(0);
                boolean dead = player.isDead();
                player.spigot().respawn();
                return dead + " " + player.isDead() + " " + near(player, to);
            }));
        });

        c.add("tp.respawn-point", "setRespawnLocation 設定後重生在指定位置", t -> {
            Player player = Ctx.bot(1, 1);
            Location to = t.remote(0);
            t.cleanup(() -> player.setRespawnLocation(null));
            t.put("result", t.main(() -> {
                player.setRespawnLocation(to, true);
                Location stored = player.getRespawnLocation();
                player.setHealth(0);
                player.spigot().respawn();
                Location now = player.getLocation();
                return (stored != null && stored.getBlockX() == to.getBlockX()) + " " + (now.distance(to) < 2);
            }));
        });

        c.add("tp.cross-world", "傳送到另一個世界再回來，立刻換到新世界並觸發 PlayerChangedWorldEvent", t -> {
            Player player = Ctx.bot(2, 1);
            Location to = new Location(nether(), 8.5, 100, 8.5);
            List<String> log = t.trace();
            t.on(PlayerChangedWorldEvent.class, e -> log.add(e.getFrom().getEnvironment() + "->" + e.getPlayer().getWorld().getEnvironment()));
            t.put("go", t.main(() -> jump(player, to) + " " + to.getWorld().getPlayers().contains(player) + " " + Ctx.world().getPlayers().contains(player)));
            t.ticks(20);
            t.put("stay", t.main(() -> near(player, to)));
            t.put("back", t.main(() -> jump(player, Ctx.home(2, 1))));
            t.ticks(10);
            t.put("log", log);
        });

        c.add("tp.cross-world-from-event", "事件內把遠方的玩家傳到另一個世界", t -> {
            Player player = Ctx.bot(3, 1);
            Location to = new Location(nether(), 1000.5, 100, 8.5);
            t.put("result", t.inEvent(0, () -> jump(player, to)));
            t.ticks(20);
            t.put("later", t.main(() -> near(player, to) + " " + player.isOnline()));
        });

        c.add("tp.entity-between-sites", "同步工作與事件把動物傳到其他已載入的地點，同一個物件仍然有效而且立刻找得到", t -> {
            Cow cow = t.main(() -> t.still(t.spot(3), Cow.class));
            t.cleanup(cow::remove);
            AtomicInteger events = new AtomicInteger();
            t.on(EntityTeleportEvent.class, e -> events.addAndGet(e.getEntity() == cow ? 1 : 0));
            t.put("in_task", t.main(() -> jump(cow, t.spot(5)) + " " + alive(cow)));
            t.put("in_event", t.inEvent(6, () -> jump(cow, t.spot(1)) + " " + alive(cow)));
            t.ticks(20);
            t.put("later", t.main(() -> near(cow, t.spot(1)) + " " + alive(cow)));
            t.put("events", events.get());
        });

        c.add("tp.entity-to-unloaded", "把動物傳到未載入的位置：回傳值、物件狀態，以及之後再傳一次的結果", t -> {
            Cow cow = t.main(() -> t.still(t.spot(3), Cow.class));
            t.cleanup(cow::remove);
            t.put("result", t.main(() -> jump(cow, t.remote(0)) + " " + alive(cow)));
            t.put("again", t.main(() -> jump(cow, t.spot(1)) + " " + alive(cow)));
        });

        c.add("tp.entity-cross-world", "把動物傳到另一個世界已載入的位置，再傳回來", t -> {
            Location to = new Location(nether(), 8.5, 100, 200.5);
            int x = to.getBlockX() >> 4;
            int z = to.getBlockZ() >> 4;
            Cow cow = t.main(() -> t.still(t.spot(4), Cow.class));
            java.util.UUID id = cow.getUniqueId();
            t.cleanup(() -> {
                Entity left = Bukkit.getEntity(id);
                if (left != null) {
                    left.remove();
                }
                to.getWorld().removePluginChunkTicket(x, z, t.plugin);
            });
            t.run(() -> to.getWorld().addPluginChunkTicket(x, z, t.plugin));
            t.put("ready", t.until(200, () -> to.getChunk().isEntitiesLoaded()));
            t.ticks(20);
            t.put("go", t.main(() -> across(cow, to)));
            t.ticks(20);
            t.put("back", t.main(() -> {
                Entity now = Bukkit.getEntity(id);
                return now == null ? "missing" : across(now, t.spot(4));
            }));
        });

        c.add("tp.vehicle-with-passenger", "有乘客的載具傳到其他地點：一般傳送與 RETAIN_PASSENGERS", t -> {
            List<Entity> made = new ArrayList<>();
            t.cleanup(() -> made.forEach(Entity::remove));
            t.put("result", t.main(() -> {
                Pig pig = t.still(t.spot(5), Pig.class);
                Chicken chicken = t.still(t.spot(5), Chicken.class);
                made.add(pig);
                made.add(chicken);
                List<Object> out = new ArrayList<>();
                out.add(pig.addPassenger(chicken));
                out.add(pig.teleport(t.spot(3)));
                out.add("riding=" + pig.getPassengers().contains(chicken));
                out.add("chicken near=" + (chicken.getLocation().distance(pig.getLocation()) < 3));
                if (!pig.getPassengers().contains(chicken)) {
                    chicken.teleport(pig);
                    pig.addPassenger(chicken);
                }
                out.add(pig.teleport(t.spot(7), TeleportFlag.EntityState.RETAIN_PASSENGERS));
                out.add("riding=" + pig.getPassengers().contains(chicken));
                out.add("chicken near=" + (chicken.getLocation().distance(pig.getLocation()) < 3));
                return out;
            }));
        });

        c.add("tp.riding-player", "騎乘中的玩家：傳送玩家、傳送載具", t -> {
            Player player = Ctx.bot(6, 1);
            Pig[] pig = new Pig[1];
            t.cleanup(() -> pig[0].remove());
            t.put("player", t.main(() -> {
                pig[0] = t.still(Ctx.home(6, 1), Pig.class);
                boolean mounted = pig[0].addPassenger(player);
                boolean returned = player.teleport(t.spot(6));
                return mounted + " " + returned + " riding=" + player.isInsideVehicle() + " " + near(player, t.spot(6));
            }));
            t.ticks(10);
            t.put("vehicle", t.main(() -> {
                player.leaveVehicle();
                pig[0].teleport(t.spot(6));
                boolean mounted = pig[0].addPassenger(player);
                boolean returned = pig[0].teleport(t.remote(0));
                return mounted + " " + returned + " riding=" + player.isInsideVehicle() + " with=" + (player.getLocation().distance(pig[0].getLocation()) < 3)
                    + " " + near(pig[0], t.remote(0));
            }));
            t.ticks(10);
            t.run(player::leaveVehicle);
        });

        c.add("tp.gather-all", "一個工作把全部玩家集合到同一點，立刻都在附近，再各自送回", t -> {
            Location to = t.main(() -> t.spot(0));
            t.put("gathered", t.main(() -> {
                int ok = 0;
                for (int site = 1; site < Ctx.sites(); site++) {
                    ok += Ctx.bot(site, 1).teleport(to) ? 1 : 0;
                }
                return ok + " " + to.getNearbyPlayers(1).size();
            }));
            t.ticks(20);
            t.put("sent_back", t.main(() -> {
                int ok = 0;
                for (int site = 1; site < Ctx.sites(); site++) {
                    Player player = Ctx.bot(site, 1);
                    ok += player.teleport(Ctx.home(site, 1)) && near(player, Ctx.home(site, 1)).equals("there") ? 1 : 0;
                }
                return ok + " " + to.getNearbyPlayers(1).size();
            }));
        });

        c.add("tp.swap", "交換兩位遠距玩家的位置", t -> {
            Player a = Ctx.bot(1, 1);
            Player b = Ctx.bot(6, 1);
            t.put("result", t.inEvent(3, () -> {
                Location first = a.getLocation();
                Location second = b.getLocation();
                boolean moved = a.teleport(second) & b.teleport(first);
                return moved + " " + near(a, second) + " " + near(b, first);
            }));
        });

        c.add("tp.chain", "同一個 tick 內連續傳送三次，每次都立刻生效，最後一次算數", t -> {
            Player player = Ctx.bot(2, 1);
            AtomicInteger events = new AtomicInteger();
            t.on(PlayerTeleportEvent.class, EventPriority.MONITOR, true, e -> events.addAndGet(e.getPlayer() == player ? 1 : 0));
            t.put("steps", t.main(() -> List.of(jump(player, t.remote(0)), jump(player, t.remote(1)), jump(player, t.spot(4)))));
            t.ticks(20);
            t.put("final", t.main(() -> near(player, t.spot(4))));
            t.put("events", events.get());
        });

        c.add("tp.async-api", "teleportAsync 完成後回傳 true，在主執行緒回呼", t -> {
            Player player = Ctx.bot(3, 1);
            Location to = t.remote(0);
            CompletableFuture<List<Object>> done = new CompletableFuture<>();
            t.run(() -> player.teleportAsync(to).thenAccept(ok -> done.complete(List.of(ok, Bukkit.isPrimaryThread(), near(player, to)))));
            t.put("callback", t.await(done));
        });

        c.add("tp.velocity-and-state", "傳送後保留血量、經驗、物品；方向依目的地", t -> {
            Player player = Ctx.bot(4, 1);
            Location to = t.remote(0);
            to.setYaw(90);
            to.setPitch(30);
            t.put("result", t.main(() -> {
                player.setLevel(7);
                player.setHealth(11);
                player.getInventory().setItem(4, new org.bukkit.inventory.ItemStack(Material.APPLE, 9));
                player.setVelocity(new Vector(0, 0.1, 0));
                player.teleport(to);
                return List.of(player.getLevel(), player.getHealth(), player.getInventory().getItem(4).getAmount(), player.getLocation().getYaw(), player.getLocation().getPitch());
            }));
            t.run(() -> {
                player.setLevel(0);
                player.setHealth(20);
            });
        });

        c.heavy("tp.many-players-many-rounds", "八位玩家各自在移動事件內傳送到隨機地點，每次都立刻到達", t -> {
            AtomicInteger good = new AtomicInteger();
            List<String> errors = t.trace();
            int rounds = 25;
            for (int round = 0; round < rounds; round++) {
                List<CompletableFuture<Boolean>> waiting = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    Player player = Ctx.bot(site, 1);
                    Location to = t.spot(ThreadLocalRandom.current().nextInt(Ctx.sites()));
                    CompletableFuture<Boolean> done = new CompletableFuture<>();
                    waiting.add(done);
                    t.plugin.onNextMove(player, e -> Ctx.complete(done, () -> jump(player, to).equals("true there") && player.isValid()));
                }
                t.run(() -> {
                    for (int site = 0; site < Ctx.sites(); site++) {
                        t.plugin.nudge(Ctx.bot(site, 1));
                    }
                });
                for (CompletableFuture<Boolean> done : waiting) {
                    try {
                        good.addAndGet(t.await(done) ? 1 : 0);
                    } catch (java.util.concurrent.TimeoutException e) {
                        throw e;
                    } catch (Exception e) {
                        if (errors.isEmpty()) {
                            t.info("first_error", SuitePlugin.describe(e));
                        }
                        errors.add(e.getClass().getSimpleName());
                    }
                }
                t.ticks(2);
            }
            t.put("arrived", good.get());
            t.put("errors", new java.util.TreeSet<>(errors));
            t.info("failed", errors.size());
            t.put("online", t.main(() -> Bukkit.getOnlinePlayers().size()));
        });
    }
}
