package lightcone.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** 跨區存取。地點之間相隔四千格以上。 */
final class CrossCases {
    private CrossCases() {
    }

    private static Inventory box(Block block) {
        return ((Container) block.getState()).getInventory();
    }

    private static int carried(Player player, Material type) {
        int sum = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            sum += item != null && item.getType() == type ? item.getAmount() : 0;
        }
        return sum;
    }

    static void add(Catalog c) {
        c.add("cross.task-all-players-blocks", "一個同步工作走訪全部線上玩家，改掉每個人腳邊的方塊並立刻讀回", t -> {
            List<Block> changed = new ArrayList<>();
            t.cleanup(() -> changed.forEach(b -> b.setType(Material.GRASS_BLOCK, false)));
            t.put("result", t.main(() -> {
                int players = 0;
                int same = 0;
                for (Player player : Bukkit.getOnlinePlayers()) {
                    players++;
                    Block under = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
                    for (int dz = -4; dz <= 4; dz++) {
                        Block block = under.getRelative(0, 0, dz);
                        block.setType(Material.GOLD_BLOCK);
                        changed.add(block);
                        same += block.getType() == Material.GOLD_BLOCK ? 1 : 0;
                    }
                }
                return players + " " + same;
            }));
            t.ticks(3);
            t.put("still_there", t.main(() -> changed.stream().filter(b -> b.getType() == Material.GOLD_BLOCK).count()));
        });

        c.add("cross.event-writes-remote-block", "事件處理函式改別的地點的方塊，立刻讀回，對方的事件也看得到", t -> {
            Block target = t.main(() -> t.block(5, 1, 0, 1));
            t.cleanup(() -> target.setType(Material.AIR));
            t.put("writer", t.inEvent(0, () -> {
                target.setType(Material.DIAMOND_BLOCK);
                return target.getType();
            }));
            t.put("owner", t.inEvent(5, () -> target.getType()));
            t.put("task", t.main(() -> target.getType()));
        });

        c.add("cross.event-reads-all-sites", "一個事件處理函式讀取全部地點的方塊與實體", t -> {
            List<Cow> cows = t.main(() -> {
                List<Cow> list = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    list.add(t.still(t.spot(site).add(1, 0, 1), Cow.class));
                }
                return list;
            });
            t.cleanup(() -> cows.forEach(Entity::remove));
            t.put("seen", t.inEvent(2, () -> {
                List<String> seen = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    Location at = t.spot(site);
                    seen.add(at.clone().add(0, -1, 0).getBlock().getType() + " "
                        + at.getWorld().getNearbyEntities(at, 3, 3, 3, e -> e.getScoreboardTags().contains(t.tag())).size()
                        + " " + cows.get(site).getLocation().distance(at.clone().add(1, 0, 1)));
                }
                return seen;
            }));
        });

        c.add("cross.remote-chest", "事件把物品放進別的地點的箱子，對方與同步工作都讀得到", t -> {
            Block chest = t.main(() -> t.temp(t.block(6, 1, 0, 1), Material.CHEST));
            t.runInEvent(1, () -> box(chest).addItem(new ItemStack(Material.EMERALD, 40)));
            t.put("after_put", t.inEvent(6, () -> EventCases.count(chest)));
            t.put("left_over", t.inEvent(3, () -> box(chest).removeItem(new ItemStack(Material.EMERALD, 50)).get(0).getAmount()));
            t.put("after_take", t.main(() -> EventCases.count(chest)));
        });

        c.heavy("cross.chest-transfer-conservation", "八個地點的事件同時在彼此的箱子之間搬物品，總數守恆", t -> {
            List<Block> chests = t.main(() -> {
                List<Block> list = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    Block block = t.temp(t.block(site, 1, 0, 1), Material.CHEST);
                    box(block).addItem(new ItemStack(Material.IRON_INGOT, 256));
                    list.add(block);
                }
                return list;
            });
            AtomicInteger moved = new AtomicInteger();
            AtomicInteger dropped = new AtomicInteger();
            Storm.run(t, 1000, site -> {
                Block from = chests.get(site);
                Block to = chests.get((site + 1 + ThreadLocalRandom.current().nextInt(Ctx.sites() - 1)) % Ctx.sites());
                int wanted = 1 + ThreadLocalRandom.current().nextInt(32);
                Inventory source = box(from);
                int missing = source.removeItem(new ItemStack(Material.IRON_INGOT, wanted)).values().stream().mapToInt(ItemStack::getAmount).sum();
                if (missing < wanted) {
                    try {
                        box(to).addItem(new ItemStack(Material.IRON_INGOT, wanted - missing)).values().forEach(source::addItem);
                    } catch (RuntimeException e) {
                        dropped.addAndGet(wanted - missing);
                        throw e;
                    }
                    moved.incrementAndGet();
                }
            });
            t.put("total", t.main(() -> chests.stream().mapToInt(EventCases::count).sum()));
            t.info("removed_before_exception", dropped.get());
            t.inv("enough_moves", moved.get() >= 500);
        });

        c.heavy("cross.remote-counter", "多個地點的事件對別處區塊的 PDC 計數讀取後加一，沒有遺失", t -> {
            NamespacedKey key = new NamespacedKey(t.plugin, "counter");
            List<Chunk> chunks = t.main(() -> {
                List<Chunk> list = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    Chunk chunk = t.spot(site).getChunk();
                    chunk.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 0);
                    list.add(chunk);
                }
                return list;
            });
            Storm storm = Storm.run(t, 1000, site -> {
                PersistentDataContainer data = chunks.get(ThreadLocalRandom.current().nextInt(Ctx.sites())).getPersistentDataContainer();
                int old = data.get(key, PersistentDataType.INTEGER);
                Storm.pause(10_000);
                data.set(key, PersistentDataType.INTEGER, old + 1);
            });
            t.put("lost", storm.done.get() - t.main(() -> {
                int sum = 0;
                for (Chunk chunk : chunks) {
                    sum += chunk.getPersistentDataContainer().get(key, PersistentDataType.INTEGER);
                    chunk.getPersistentDataContainer().remove(key);
                }
                return sum;
            }));
        });

        c.heavy("cross.player-item-exchange", "事件把物品從一位玩家交給遠方另一位玩家，總數守恆", t -> {
            List<Player> players = Ctx.bots();
            t.run(() -> players.forEach(p -> p.getInventory().addItem(new ItemStack(Material.EMERALD, 128))));
            AtomicInteger moved = new AtomicInteger();
            AtomicInteger dropped = new AtomicInteger();
            Storm.run(t, 1000, site -> {
                Player from = players.get(ThreadLocalRandom.current().nextInt(players.size()));
                Player to = players.get(ThreadLocalRandom.current().nextInt(players.size()));
                int amount = 1 + ThreadLocalRandom.current().nextInt(20);
                if (from != to && from.getInventory().containsAtLeast(new ItemStack(Material.EMERALD), amount)) {
                    from.getInventory().removeItem(new ItemStack(Material.EMERALD, amount));
                    try {
                        to.getInventory().addItem(new ItemStack(Material.EMERALD, amount)).values().forEach(from.getInventory()::addItem);
                    } catch (RuntimeException e) {
                        dropped.addAndGet(amount);
                        throw e;
                    }
                    moved.incrementAndGet();
                }
            });
            t.put("total", t.main(() -> players.stream().mapToInt(p -> carried(p, Material.EMERALD)).sum()));
            t.info("removed_before_exception", dropped.get());
            t.inv("enough_moves", moved.get() >= 500);
        });

        c.add("cross.give-all-players", "事件處理函式給全部線上玩家物品", t -> {
            t.put("leftovers", t.inEvent(7, () -> {
                int left = 0;
                for (Player player : Bukkit.getOnlinePlayers()) {
                    left += player.getInventory().addItem(new ItemStack(Material.COOKIE, 3)).size();
                }
                return left;
            }));
            t.put("total", t.main(() -> Ctx.bots().stream().mapToInt(p -> carried(p, Material.COOKIE)).sum()));
        });

        c.add("cross.spawn-and-remove", "同步工作在八個地點生成實體，立刻有效、查得到，移除後立刻消失", t -> {
            List<Entity> all = new ArrayList<>();
            t.cleanup(() -> all.forEach(Entity::remove));
            t.put("spawned", t.main(() -> {
                int valid = 0;
                int near = 0;
                for (int site = 0; site < Ctx.sites(); site++) {
                    for (int i = 0; i < 3; i++) {
                        Cow cow = t.still(t.spot(site).add(i, 0, 0), Cow.class);
                        all.add(cow);
                        valid += cow.isValid() && Bukkit.getEntity(cow.getUniqueId()) == cow ? 1 : 0;
                    }
                    near += t.spot(site).getNearbyEntitiesByType(Cow.class, 4).size();
                }
                return valid + " " + near;
            }));
            t.ticks(3);
            t.put("removed", t.main(() -> {
                int invalid = 0;
                int near = 0;
                for (Entity entity : all) {
                    entity.remove();
                    invalid += entity.isValid() ? 0 : 1;
                }
                for (int site = 0; site < Ctx.sites(); site++) {
                    near += t.spot(site).getNearbyEntitiesByType(Cow.class, 4).size();
                }
                return invalid + " " + near;
            }));
            t.ticks(2);
            t.put("lookup_after", t.main(() -> all.stream().filter(e -> Bukkit.getEntity(e.getUniqueId()) != null).count()));
        });

        c.add("cross.spawn-remote-from-event", "事件在別的地點生成實體，對方的事件立刻查得到", t -> {
            Cow cow = t.inEvent(0, () -> t.still(t.spot(4), Cow.class));
            t.cleanup(cow::remove);
            t.put("owner_sees", t.inEvent(4, () -> cow.isValid() + " " + t.spot(4).getNearbyEntitiesByType(Cow.class, 2).size()));
            t.put("removed_by_other", t.inEvent(6, () -> {
                cow.remove();
                return cow.isValid() + " " + t.spot(4).getNearbyEntitiesByType(Cow.class, 2).size();
            }));
        });

        c.add("cross.world-entity-list", "World.getEntities 與 getEntitiesByClass 一次涵蓋所有地點", t -> {
            List<Cow> cows = t.main(() -> {
                List<Cow> list = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    list.add(t.still(t.spot(site), Cow.class));
                    list.add(t.still(t.spot(site).add(2, 0, 0), Cow.class));
                }
                return list;
            });
            t.cleanup(() -> cows.forEach(Entity::remove));
            t.put("in_task", t.main(() -> tagged(t)));
            t.put("in_event", t.inEvent(3, () -> tagged(t)));
            t.put("clear_all", t.main(() -> {
                for (Entity entity : Ctx.world().getEntities()) {
                    if (entity.getScoreboardTags().contains(t.tag())) {
                        entity.remove();
                    }
                }
                return tagged(t);
            }));
        });

        c.add("cross.nearby-entities", "getNearbyEntities 的多種寫法在別的地點得到相同數量", t -> {
            List<Cow> cows = t.main(() -> {
                List<Cow> list = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    list.add(t.still(t.spot(5).add(i, 0, 0), Cow.class));
                }
                return list;
            });
            t.cleanup(() -> cows.forEach(Entity::remove));
            for (String where : List.of("task", "event")) {
                java.util.concurrent.Callable<List<Integer>> body = () -> {
                    Location at = t.spot(5);
                    return List.of(cows.get(0).getNearbyEntities(1.2, 2, 2).size(), cows.get(0).getNearbyEntities(9, 1, 0.4).size(),
                        at.getWorld().getNearbyEntities(at, 2.2, 1, 0.4).size(), at.getNearbyLivingEntities(3).size(),
                        at.getNearbyPlayers(200).size());
                };
                t.put(where, where.equals("task") ? t.main(body) : t.inEvent(2, body));
            }
        });

        c.add("cross.remote-entity-state", "事件修改別的地點實體的名稱、血量、PDC 與標籤", t -> {
            NamespacedKey key = new NamespacedKey(t.plugin, "note");
            Cow cow = t.main(() -> t.still(t.spot(7), Cow.class));
            t.cleanup(cow::remove);
            t.runInEvent(1, () -> {
                cow.setCustomName("compat");
                cow.damage(3);
                cow.getPersistentDataContainer().set(key, PersistentDataType.STRING, "from-1");
                cow.addScoreboardTag("touched");
                cow.setFireTicks(0);
            });
            t.put("owner_sees", t.inEvent(7, () -> List.of(cow.getCustomName(), cow.getHealth(),
                cow.getPersistentDataContainer().get(key, PersistentDataType.STRING), cow.getScoreboardTags().contains("touched"))));
        });

        c.add("cross.unloaded-chunk", "同步工作與事件對未載入的區塊呼叫 getChunkAt，立刻可用", t -> {
            java.util.function.Function<Location, List<Object>> visit = at -> {
                World world = at.getWorld();
                int x = at.getBlockX() >> 4;
                int z = at.getBlockZ() >> 4;
                boolean before = world.isChunkLoaded(x, z);
                Chunk chunk = world.getChunkAt(x, z);
                return List.of(before, chunk.isLoaded(), world.isChunkLoaded(x, z), chunk.getBlock(3, SuitePlugin.GROUND, 3).getType(),
                    chunk.getX() == x && chunk.getZ() == z, chunk.getEntities().length);
            };
            t.put("in_task", t.main(() -> visit.apply(t.remote(0))));
            t.put("in_event", t.inEvent(4, () -> visit.apply(t.remote(1))));
        });

        c.add("cross.unloaded-highest-block", "未載入位置的 getHighestBlockAt 與 getHighestBlockYAt", t -> {
            java.util.function.Function<Location, List<Object>> visit = at -> {
                Block top = at.getWorld().getHighestBlockAt(at);
                return List.of(top.getY(), top.getType(), at.getWorld().getHighestBlockYAt(at.getBlockX() + 40, at.getBlockZ()));
            };
            t.put("in_task", t.main(() -> visit.apply(t.remote(0))));
            t.put("in_event", t.inEvent(0, () -> visit.apply(t.remote(1))));
        });

        c.add("cross.unloaded-block-write", "事件直接改未載入位置的方塊，之後的同步工作讀得到", t -> {
            Location at = t.remote(0);
            t.put("in_event", t.inEvent(3, () -> {
                at.getBlock().setType(Material.EMERALD_BLOCK);
                return at.getBlock().getType();
            }));
            t.ticks(5);
            t.put("in_task", t.main(() -> at.getBlock().getType()));
        });

        c.add("cross.break-and-drops", "breakNaturally 在每個地點都掉出剛好一個物品", t -> {
            t.cleanup(() -> {
                for (int site = 0; site < Ctx.sites(); site++) {
                    t.sweep(t.spot(site), 5);
                }
            });
            t.put("in_task", t.main(() -> {
                int broken = 0;
                for (int site = 0; site < Ctx.sites(); site++) {
                    Block block = t.block(site, 1, 0, 1);
                    block.setType(Material.STONE);
                    broken += block.breakNaturally(new ItemStack(Material.IRON_PICKAXE)) && block.getType() == Material.AIR ? 1 : 0;
                }
                return broken;
            }));
            t.put("in_event", t.inEvent(0, () -> {
                Block block = t.block(6, 3, 0, 3);
                block.setType(Material.STONE);
                return block.breakNaturally(new ItemStack(Material.WOODEN_PICKAXE)) + " " + block.getType();
            }));
            t.ticks(10);
            t.put("drops", t.main(() -> {
                List<Integer> drops = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    drops.add(EventCases.dropped(t.spot(site), 5, Material.COBBLESTONE));
                }
                return drops;
            }));
        });

        c.add("cross.dropped-item-conservation", "八個地點各丟十疊物品，合併後總數不變", t -> {
            t.cleanup(() -> {
                for (int site = 0; site < Ctx.sites(); site++) {
                    t.sweep(t.spot(site), 4);
                }
            });
            t.run(() -> {
                for (int site = 0; site < Ctx.sites(); site++) {
                    for (int i = 0; i < 10; i++) {
                        Ctx.world().dropItemNaturally(t.spot(site).add(1, 0, 1), new ItemStack(Material.BRICK, 7));
                    }
                }
            });
            t.ticks(40);
            t.put("amounts", t.main(() -> {
                List<Integer> amounts = new ArrayList<>();
                for (int site = 0; site < Ctx.sites(); site++) {
                    amounts.add(EventCases.dropped(t.spot(site), 5, Material.BRICK));
                }
                return amounts;
            }));
        });

        c.add("cross.remote-sign", "改別的地點的告示牌：BlockState.update 回傳值與讀回的文字", t -> {
            Block block = t.main(() -> t.temp(t.block(2, 1, 0, 1), Material.OAK_SIGN));
            t.put("update", t.inEvent(5, () -> {
                Sign sign = (Sign) block.getState();
                sign.getSide(Side.FRONT).setLine(0, "第一行");
                sign.getSide(Side.FRONT).setLine(2, "compat");
                return sign.update();
            }));
            t.put("lines", t.inEvent(2, () -> List.of(((Sign) block.getState()).getSide(Side.FRONT).getLines())));
        });

        c.add("cross.remote-physics", "事件在別的地點放紅石方塊，紅石燈立刻亮；移除後熄滅", t -> {
            Block lamp = t.main(() -> t.temp(t.block(6, 1, 0, 1), Material.REDSTONE_LAMP));
            Block power = t.main(() -> t.block(6, 2, 0, 1));
            t.cleanup(() -> power.setType(Material.AIR));
            t.put("on", t.inEvent(0, () -> {
                power.setType(Material.REDSTONE_BLOCK);
                return ((Lightable) lamp.getBlockData()).isLit();
            }));
            t.put("off_at_once", t.inEvent(1, () -> {
                power.setType(Material.AIR);
                return !((Lightable) lamp.getBlockData()).isLit();
            }));
            t.ticks(10);
            t.put("off_later", t.main(() -> !((Lightable) lamp.getBlockData()).isLit()));
        });

        c.add("cross.fill-area", "同步工作一次改四千多個方塊，跨越多個未載入的區塊", t -> {
            Location at = t.remote(0);
            t.put("changed", t.main(() -> {
                int changed = 0;
                for (int x = 0; x < 64; x++) {
                    for (int z = 0; z < 64; z++) {
                        Block block = at.getWorld().getBlockAt(at.getBlockX() + x, at.getBlockY(), at.getBlockZ() + z);
                        block.setType(Material.SMOOTH_STONE, false);
                        changed += block.getType() == Material.SMOOTH_STONE ? 1 : 0;
                    }
                }
                return changed;
            }));
            t.put("counted", t.main(() -> {
                int found = 0;
                for (int x = -1; x <= 64; x++) {
                    for (int z = -1; z <= 64; z++) {
                        found += at.getWorld().getBlockAt(at.getBlockX() + x, at.getBlockY(), at.getBlockZ() + z).getType() == Material.SMOOTH_STONE ? 1 : 0;
                    }
                }
                return found;
            }));
        });

        c.add("cross.loaded-chunks", "World.getLoadedChunks 包含每個地點，走訪實體與方塊實體不出錯", t -> {
            Block chest = t.main(() -> t.temp(t.block(3, 1, 0, 1), Material.CHEST));
            t.put("result", t.main(() -> {
                Map<Integer, Integer> perSite = new TreeMap<>();
                int chests = 0;
                for (Chunk chunk : Ctx.world().getLoadedChunks()) {
                    Location corner = new Location(Ctx.world(), chunk.getX() * 16, 0, chunk.getZ() * 16);
                    int site = Ctx.siteOf(corner);
                    if (corner.getX() < 20_000 && site >= 0 && site < Ctx.sites() && corner.distance(new Location(Ctx.world(), Ctx.site(site).getX(), 0, Ctx.site(site).getZ())) < 60) {
                        perSite.merge(site, 1, Integer::sum);
                    }
                    for (var state : chunk.getTileEntities()) {
                        chests += state.getBlock().equals(chest) ? 1 : 0;
                    }
                    for (Entity ignored : chunk.getEntities()) {
                        chunk.getX();
                    }
                }
                return perSite + " chests=" + chests;
            }));
        });

        c.add("cross.chunk-async-callback", "getChunkAtAsync 完成後在主執行緒回呼，區塊已載入", t -> {
            Location at = t.remote(0);
            CompletableFuture<List<Object>> done = new CompletableFuture<>();
            t.run(() -> at.getWorld().getChunkAtAsync(at).thenAccept(chunk -> done.complete(
                List.of(Bukkit.isPrimaryThread(), chunk.isLoaded(), chunk.getBlock(0, SuitePlugin.GROUND, 0).getType()))));
            t.put("callback", t.await(done));
            CompletableFuture<Boolean> fromAsync = new CompletableFuture<>();
            Location other = t.remote(1);
            t.async(() -> other.getWorld().getChunkAtAsync(other).thenAccept(chunk -> fromAsync.complete(Bukkit.isPrimaryThread())));
            t.put("requested_off_thread", t.await(fromAsync));
        });

        c.add("cross.chunk-ticket", "外掛區塊票券讓遠方區塊保持載入，移除後查不到", t -> {
            Location at = t.remote(0);
            int x = at.getBlockX() >> 4;
            int z = at.getBlockZ() >> 4;
            World world = at.getWorld();
            t.cleanup(() -> world.removePluginChunkTicket(x, z, t.plugin));
            t.put("add", t.main(() -> List.of(world.addPluginChunkTicket(x, z, t.plugin), world.addPluginChunkTicket(x, z, t.plugin), world.isChunkLoaded(x, z))));
            t.ticks(120);
            t.put("kept", t.main(() -> List.of(world.isChunkLoaded(x, z), world.getPluginChunkTickets(x, z).contains(t.plugin))));
            t.put("remove", t.main(() -> List.of(world.removePluginChunkTicket(x, z, t.plugin), world.removePluginChunkTicket(x, z, t.plugin),
                world.getPluginChunkTickets(x, z).size())));
        });

        c.add("cross.chunk-snapshot-async", "同步取得區塊快照，非同步讀取", t -> {
            Block mark = t.main(() -> t.temp(t.block(1, 1, 0, 1), Material.LAPIS_BLOCK));
            ChunkSnapshot snapshot = t.main(() -> mark.getChunk().getChunkSnapshot());
            t.put("types", t.async(() -> List.of(snapshot.getBlockType(mark.getX() & 15, mark.getY(), mark.getZ() & 15),
                snapshot.getBlockType(mark.getX() & 15, SuitePlugin.GROUND, mark.getZ() & 15))));
        });

        c.add("cross.off-thread-access", "在非同步執行緒改世界、傳送、執行指令時丟出的例外", t -> {
            Player player = Ctx.bot(0, 1);
            Location at = t.spot(0);
            t.put("spawn", t.async(() -> Ctx.thrown(() -> at.getWorld().spawn(at, Cow.class))));
            t.put("command", t.async(() -> Ctx.thrown(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "compatecho x"))));
            t.put("teleport", t.async(() -> Ctx.thrown(() -> player.teleport(at))));
            t.put("effect", t.async(() -> Ctx.thrown(() -> player.addPotionEffect(
                new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.SPEED, 20, 0)))));
            t.put("unload_world", t.async(() -> Ctx.thrown(() -> Bukkit.unloadWorld("compat_none", false))));
            t.put("create_explosion", t.async(() -> Ctx.thrown(() -> at.getWorld().createExplosion(at, 0))));
        });

        c.heavy("cross.world-frozen-in-task", "同步工作執行期間，所有地點的紅石都停住", t -> {
            AtomicInteger moved = new AtomicInteger();
            AtomicInteger changed = new AtomicInteger();
            List<List<Boolean>> samples = new ArrayList<>();
            for (int round = 0; round < 20; round++) {
                t.run(() -> {
                    List<Boolean> before = clocks();
                    Storm.pause(20_000_000);
                    if (!before.equals(clocks())) {
                        moved.incrementAndGet();
                    }
                    samples.add(before);
                });
                t.ticks(1);
            }
            for (int i = 1; i < samples.size(); i++) {
                changed.addAndGet(samples.get(i).equals(samples.get(i - 1)) ? 0 : 1);
            }
            t.put("moved_during_task", moved.get());
            t.inv("clocks_are_running", changed.get() >= 5);
        });

        c.heavy("cross.world-frozen-in-event", "事件讀過別的地點之後，直到處理函式結束那裡都停住", t -> {
            AtomicInteger moved = new AtomicInteger();
            for (int round = 0; round < 20; round++) {
                t.runInEvent(round % Ctx.sites(), () -> {
                    clocks();
                    List<Boolean> before = clocks();
                    Storm.pause(20_000_000);
                    if (!before.equals(clocks())) {
                        moved.incrementAndGet();
                    }
                });
            }
            t.put("moved_during_event", moved.get());
        });

        c.add("cross.remote-explosion", "事件在別的地點製造爆炸，呼叫後立刻讀到結果", t -> {
            Block glass = t.main(() -> t.temp(t.block(5, 3, 4, 3), Material.GLASS));
            t.cleanup(() -> t.sweep(t.spot(5), 8));
            t.put("result", t.inEvent(1, () -> {
                Location at = glass.getLocation().add(1.5, 0.5, 0.5);
                return at.getWorld().createExplosion(at, 2, false, true) + " " + glass.getType();
            }));
        });
    }

    private static String tagged(Ctx t) {
        long all = Ctx.world().getEntities().stream().filter(e -> e.getScoreboardTags().contains(t.tag())).count();
        long typed = Ctx.world().getEntitiesByClass(Cow.class).stream().filter(e -> e.getScoreboardTags().contains(t.tag())).count();
        return all + " " + typed + " players=" + Ctx.world().getPlayers().size();
    }

    /** 每個地點一個紅石時鐘目前的狀態。 */
    private static List<Boolean> clocks() {
        List<Boolean> state = new ArrayList<>();
        for (int site = 0; site < Ctx.sites(); site++) {
            for (int i = 0; i < 4; i++) {
                Block block = Ctx.site(site).add(10, 0, -12 + 2 * i).getBlock();
                state.add(((Powerable) block.getBlockData()).isPowered());
            }
        }
        return state;
    }
}
