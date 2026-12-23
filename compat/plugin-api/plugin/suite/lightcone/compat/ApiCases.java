package lightcone.compat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.advancement.Advancement;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.structure.Structure;
import org.bukkit.util.BlockVector;

/** 伺服器 API。 */
final class ApiCases {
    private ApiCases() {
    }

    /** 只有一層石頭的世界。 */
    static final class OneLayer extends ChunkGenerator {
        @Override
        public void generateNoise(WorldInfo info, Random random, int chunkX, int chunkZ, ChunkData data) {
            data.setRegion(0, 64, 0, 16, 65, 16, Material.STONE);
        }
    }

    private static final class Menu implements InventoryHolder {
        private final Inventory inventory = Bukkit.createInventory(this, 27, Component.text("選單"));

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    interface Greeter {
        String greet();
    }

    static void add(Catalog c) {
        c.add("life.enable-order", "onLoad、onEnable、ServerLoadEvent 的順序與當時狀態", t -> t.put("log", t.plugin.lifecycle));

        c.add("life.join-event", "每位玩家加入都觸發一次 PlayerJoinEvent，當下在線上而且有效", t -> {
            t.put("joins", t.plugin.joins());
            t.put("seen", t.plugin.joinStates());
            t.put("online", t.main(() -> Bukkit.getOnlinePlayers().size()));
        });

        c.add("api.player-lookup", "線上玩家的各種查詢方式", t -> t.put("result", t.main(() -> {
            Player player = Ctx.bot(3, 0);
            return List.of(Bukkit.getPlayer(player.getUniqueId()) == player, Bukkit.getPlayerExact("B0003") == player, Bukkit.getPlayer("b0003") == player,
                Bukkit.matchPlayer("b000").size(), Bukkit.getOfflinePlayer(player.getUniqueId()).isOnline(), Bukkit.getEntity(player.getUniqueId()) == player,
                Bukkit.getOnlinePlayers().contains(player), player.hasPlayedBefore());
        })));

        c.add("api.scoreboard-own", "自訂記分板：目標、分數、顯示位置、指派給玩家", t -> {
            Player player = Ctx.bot(0, 0);
            t.cleanup(() -> player.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard()));
            t.put("result", t.main(() -> {
                Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
                Objective objective = board.registerNewObjective("side", Criteria.DUMMY, Component.text("標題"));
                objective.setDisplaySlot(DisplaySlot.SIDEBAR);
                objective.getScore("甲").setScore(3);
                objective.getScore("乙").setScore(9);
                player.setScoreboard(board);
                board.resetScores("甲");
                return List.of(player.getScoreboard() == board, board.getObjective(DisplaySlot.SIDEBAR).getName(), objective.getScore("乙").getScore(),
                    board.getEntries(), objective.getScore("甲").isScoreSet());
            }));
            t.put("duplicate", t.main(() -> Ctx.thrown(() -> player.getScoreboard().registerNewObjective("side", Criteria.DUMMY, Component.text("x")))));
            t.put("from_event", t.inEvent(5, () -> {
                player.getScoreboard().getObjective("side").getScore("乙").setScore(10);
                return player.getScoreboard().getObjective("side").getScore("乙").getScore();
            }));
        });

        c.add("api.scoreboard-team", "主記分板隊伍：成員、前綴、友軍傷害、解散", t -> t.put("result", t.main(() -> {
            Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
            Team red = board.registerNewTeam("compat_red");
            Team blue = board.registerNewTeam("compat_blue");
            red.prefix(Component.text("[紅]"));
            red.setAllowFriendlyFire(false);
            red.addEntry(Ctx.bot(0, 0).getName());
            red.addEntry(Ctx.bot(4, 0).getName());
            blue.addEntry(Ctx.bot(4, 0).getName());
            List<Object> out = new ArrayList<>(List.of(red.getEntries(), blue.getEntries(), board.getEntryTeam(Ctx.bot(4, 0).getName()).getName(), red.getPrefix(), red.allowFriendlyFire()));
            red.unregister();
            blue.unregister();
            out.add(board.getEntryTeam(Ctx.bot(0, 0).getName()) == null);
            out.add(Ctx.thrown(red::getEntries));
            return out;
        })));

        c.add("api.boss-bar", "Boss Bar 顯示給全部玩家、更新進度、移除", t -> t.put("result", t.main(() -> {
            BossBar bar = Bukkit.createBossBar("compat", BarColor.RED, BarStyle.SEGMENTED_10);
            Bukkit.getOnlinePlayers().forEach(bar::addPlayer);
            bar.setProgress(0.25);
            List<Object> out = new ArrayList<>(List.of(bar.getPlayers().size(), bar.getProgress(), bar.isVisible(), Ctx.thrown(() -> bar.setProgress(1.5))));
            bar.removePlayer(Ctx.bot(7, 0));
            out.add(bar.getPlayers().size());
            bar.removeAll();
            out.add(bar.getPlayers().size());
            return out;
        })));

        c.add("api.permission-attachment", "附加權限立刻生效，子權限、覆寫與移除", t -> t.put("result", t.main(() -> {
            Player player = Ctx.bot(2, 0);
            List<Object> out = new ArrayList<>();
            out.add(player.hasPermission("compat.parent") + "/" + player.isPermissionSet("compat.parent"));
            PermissionAttachment attachment = player.addAttachment(t.plugin);
            attachment.setPermission("compat.parent", true);
            out.add(player.hasPermission("compat.parent") + " " + player.hasPermission("compat.child.a") + " " + player.hasPermission("compat.child.b"));
            attachment.setPermission("compat.child.b", true);
            out.add(player.hasPermission("compat.child.b"));
            attachment.unsetPermission("compat.parent");
            out.add(player.hasPermission("compat.child.a"));
            out.add(attachment.remove());
            out.add(player.hasPermission("compat.child.b"));
            return out;
        })));

        c.add("api.permission-timed", "有期限的附加權限到期後自動移除", t -> {
            Player player = Ctx.bot(2, 0);
            t.put("at_first", t.main(() -> {
                player.addAttachment(t.plugin, "compat.special", true, 5);
                return player.hasPermission("compat.special");
            }));
            t.ticks(10);
            t.put("later", t.main(() -> player.hasPermission("compat.special")));
        });

        c.add("api.services", "服務註冊、優先順序、跨外掛取得與取消註冊", t -> t.put("result", t.main(() -> {
            ServicesManager services = Bukkit.getServicesManager();
            Greeter low = () -> "low";
            Greeter high = () -> "high";
            services.register(Greeter.class, low, t.plugin, ServicePriority.Low);
            services.register(Greeter.class, high, t.plugin.helper(), ServicePriority.High);
            RegisteredServiceProvider<Greeter> best = services.getRegistration(Greeter.class);
            List<Object> out = new ArrayList<>(List.of(best.getProvider().greet(), best.getPlugin().getName(), services.getRegistrations(Greeter.class).size()));
            services.unregister(Greeter.class, high);
            out.add(services.load(Greeter.class).greet());
            services.unregister(low);
            out.add(services.isProvidedFor(Greeter.class));
            return out;
        })));

        c.add("api.plugin-messaging", "外掛訊息頻道的註冊、收訊與送訊", t -> {
            List<String> got = t.trace();
            String channel = "compat:main";
            Messenger messenger = Bukkit.getMessenger();
            t.cleanup(() -> {
                messenger.unregisterIncomingPluginChannel(t.plugin);
                messenger.unregisterOutgoingPluginChannel(t.plugin);
            });
            t.put("result", t.main(() -> {
                messenger.registerIncomingPluginChannel(t.plugin, channel, (name, player, data) -> got.add(name + " " + player.getName() + " " + new String(data, StandardCharsets.UTF_8)));
                List<Object> out = new ArrayList<>();
                out.add(Ctx.thrown(() -> Ctx.bot(1, 0).sendPluginMessage(t.plugin, channel, new byte[] {1})));
                messenger.registerOutgoingPluginChannel(t.plugin, channel);
                out.add(Ctx.thrown(() -> Ctx.bot(1, 0).sendPluginMessage(t.plugin, channel, new byte[] {1})));
                out.add(Ctx.thrown(() -> Ctx.bot(1, 0).sendPluginMessage(t.plugin, "nocolon", new byte[] {1})));
                messenger.dispatchIncomingMessage(Ctx.bot(4, 0), channel, "payload".getBytes(StandardCharsets.UTF_8));
                out.add(messenger.isIncomingChannelRegistered(t.plugin, channel));
                out.add(messenger.isOutgoingChannelRegistered(t.plugin, channel));
                return out;
            }));
            t.put("received", got);
        });

        c.add("api.metadata", "方塊、實體、玩家的 metadata，不同事件之間共用", t -> {
            Block block = t.main(() -> t.temp(t.block(3, 1, 0, 1), Material.STONE));
            Cow cow = t.main(() -> t.still(t.spot(3), Cow.class));
            Player player = Ctx.bot(6, 0);
            t.cleanup(() -> {
                cow.remove();
                block.removeMetadata("compat", t.plugin);
            });
            t.runInEvent(3, () -> {
                block.setMetadata("compat", new FixedMetadataValue(t.plugin, 11));
                cow.setMetadata("compat", new FixedMetadataValue(t.plugin, "cow"));
                player.setMetadata("compat", new FixedMetadataValue(t.plugin, true));
            });
            t.put("read", t.inEvent(1, () -> List.of(block.getMetadata("compat").get(0).asInt(), cow.getMetadata("compat").get(0).asString(),
                player.getMetadata("compat").get(0).asBoolean(), block.getWorld().getBlockAt(block.getLocation()).hasMetadata("compat"))));
            t.put("removed", t.main(() -> {
                player.removeMetadata("compat", t.plugin);
                return player.hasMetadata("compat") + " " + cow.hasMetadata("compat");
            }));
        });

        c.add("api.pdc", "物品、實體、區塊、方塊實體、玩家、世界的持久資料", t -> {
            NamespacedKey key = new NamespacedKey(t.plugin, "data");
            Block chest = t.main(() -> t.temp(t.block(4, 1, 0, 1), Material.CHEST));
            Cow cow = t.main(() -> t.still(t.spot(4), Cow.class));
            t.cleanup(cow::remove);
            t.put("result", t.inEvent(4, () -> {
                List<Object> out = new ArrayList<>();
                List<PersistentDataHolder> holders = List.of(cow, chest.getChunk(), Ctx.bot(4, 0), Ctx.world());
                for (PersistentDataHolder holder : holders) {
                    holder.getPersistentDataContainer().set(key, PersistentDataType.LONG, 77L);
                    out.add(holder.getPersistentDataContainer().get(key, PersistentDataType.LONG));
                    holder.getPersistentDataContainer().remove(key);
                    out.add(holder.getPersistentDataContainer().has(key));
                }
                Chest state = (Chest) chest.getState();
                state.getPersistentDataContainer().set(key, PersistentDataType.STRING, "box");
                out.add(((Chest) chest.getState()).getPersistentDataContainer().has(key));
                state.update();
                out.add(((Chest) chest.getState()).getPersistentDataContainer().get(key, PersistentDataType.STRING));
                ItemStack item = new ItemStack(Material.PAPER);
                item.editMeta(meta -> meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER_ARRAY, new int[] {1, 2, 3}));
                ((Chest) chest.getState()).getInventory().addItem(item);
                out.add(((Chest) chest.getState()).getInventory().getItem(0).getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.INTEGER_ARRAY).length);
                return out;
            }));
        });

        c.add("api.item-meta", "物品名稱、說明、附魔，經過位元組與 YAML 序列化後相同", t -> t.put("result", t.main(() -> {
            ItemStack item = new ItemStack(Material.DIAMOND_PICKAXE);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName("§b相容");
            meta.setLore(List.of("第一行", "第二行"));
            meta.addEnchant(Enchantment.EFFICIENCY, 7, true);
            meta.setUnbreakable(true);
            boolean set = item.setItemMeta(meta);
            ItemStack bytes = ItemStack.deserializeBytes(item.serializeAsBytes());
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("item", item);
            YamlConfiguration copy = new YamlConfiguration();
            copy.loadFromString(yaml.saveToString());
            return List.of(set, bytes.equals(item), copy.getItemStack("item").isSimilar(item), bytes.getItemMeta().getLore(), bytes.getEnchantmentLevel(Enchantment.EFFICIENCY),
                item.isSimilar(new ItemStack(Material.DIAMOND_PICKAXE)));
        })));

        c.add("api.player-inventory", "玩家物品欄：放滿、剩餘、移除、裝備", t -> t.put("result", t.main(() -> {
            Player player = Ctx.bot(5, 0);
            Inventory inventory = player.getInventory();
            List<Object> out = new ArrayList<>();
            Map<Integer, ItemStack> left = inventory.addItem(new ItemStack(Material.DIRT, 64 * 36 + 10));
            out.add(left.get(0).getAmount());
            out.add(inventory.firstEmpty());
            out.add(inventory.removeItem(new ItemStack(Material.DIRT, 100)).size());
            out.add(inventory.contains(Material.DIRT, 64 * 36 - 100));
            out.add(inventory.contains(Material.DIRT, 64 * 36 - 99));
            inventory.clear();
            out.add(inventory.isEmpty());
            player.getInventory().setHelmet(new ItemStack(Material.IRON_HELMET));
            player.getEquipment().setItemInOffHand(new ItemStack(Material.SHIELD));
            out.add(player.getInventory().getItem(39).getType());
            out.add(player.getInventory().getItem(40).getType());
            return out;
        })));

        c.add("api.menu", "開關選單：開啟與關閉事件、InventoryHolder、檢視者", t -> {
            Player player = Ctx.bot(6, 0);
            List<String> log = t.trace();
            t.on(InventoryOpenEvent.class, e -> log.add("open " + e.getPlayer().getName() + " " + (e.getInventory().getHolder() instanceof Menu)));
            t.on(InventoryCloseEvent.class, e -> log.add("close " + e.getPlayer().getName() + " " + e.getReason()));
            Menu menu = t.main(Menu::new);
            t.put("open", t.main(() -> {
                boolean opened = player.openInventory(menu.getInventory()) != null;
                return List.of(opened, player.getOpenInventory().getTopInventory().getHolder() == menu, menu.getInventory().getViewers().size(), player.getOpenInventory().getTitle());
            }));
            t.ticks(5);
            t.put("close", t.main(() -> {
                player.closeInventory();
                return menu.getInventory().getViewers().size() + " " + player.getOpenInventory().getType();
            }));
            t.put("log", log);
        });

        c.add("api.menu-shared", "兩位遠距玩家同時開同一個選單，一人放入的物品另一人立刻看得到", t -> {
            Player a = Ctx.bot(1, 0);
            Player b = Ctx.bot(7, 0);
            Inventory menu = t.main(() -> Bukkit.createInventory(null, 9));
            t.cleanup(() -> {
                a.closeInventory();
                b.closeInventory();
            });
            t.put("viewers", t.main(() -> {
                a.openInventory(menu);
                b.openInventory(menu);
                return menu.getViewers().size();
            }));
            t.runInEvent(1, () -> a.getOpenInventory().getTopInventory().setItem(3, new ItemStack(Material.CLOCK, 2)));
            t.put("other_sees", t.inEvent(7, () -> b.getOpenInventory().getTopInventory().getItem(3).getAmount()));
        });

        c.add("api.chest-menu", "玩家開啟遠方的箱子，關閉後檢視者歸零", t -> {
            Block chest = t.main(() -> t.temp(t.block(2, 1, 0, 1), Material.CHEST));
            Player player = Ctx.bot(2, 0);
            t.put("open", t.main(() -> {
                Inventory inventory = ((Chest) chest.getState()).getInventory();
                player.openInventory(inventory);
                return inventory.getViewers().size();
            }));
            t.put("close", t.main(() -> {
                player.closeInventory();
                return ((Chest) chest.getState()).getInventory().getViewers().size();
            }));
        });

        c.add("api.config", "預設設定檔、寫回、重新載入與外掛內的資源檔", t -> t.put("result", t.main(() -> {
            Plugin plugin = t.plugin;
            File file = new File(plugin.getDataFolder(), "config.yml");
            Files.deleteIfExists(file.toPath());
            plugin.reloadConfig();
            List<Object> out = new ArrayList<>();
            out.add(plugin.getConfig().getString("greeting") + " " + plugin.getConfig().getInt("limits.homes") + " " + plugin.getConfig().getStringList("worlds"));
            plugin.saveDefaultConfig();
            out.add(file.isFile());
            plugin.getConfig().set("limits.homes", 9);
            plugin.saveConfig();
            plugin.getConfig().set("limits.homes", 1);
            plugin.reloadConfig();
            out.add(plugin.getConfig().getInt("limits.homes"));
            out.add(plugin.getConfig().getDouble("limits.ratio"));
            plugin.saveResource("notice.txt", true);
            out.add(Files.readString(new File(plugin.getDataFolder(), "notice.txt").toPath()).trim());
            return out;
        })));

        c.add("api.plugin-cycle", "執行期停用再啟用外掛：監聽者、服務、指令與事件", t -> {
            Plugin victim = Bukkit.getPluginManager().getPlugin("VictimCycle");
            Function<String, Object> api = SchedulerCases.victim(victim);
            List<String> log = t.trace();
            t.on(PluginDisableEvent.class, e -> log.add("disable " + e.getPlugin().getName()));
            t.on(PluginEnableEvent.class, e -> log.add("enable " + e.getPlugin().getName()));
            t.ticks(10);
            t.inv("listening_before", (int) api.apply("events") > 0);
            int at = t.main(() -> {
                Bukkit.getPluginManager().disablePlugin(victim);
                return (int) api.apply("events");
            });
            t.ticks(10);
            t.put("events_while_disabled", (int) api.apply("events") - at);
            t.put("service_while_disabled", t.main(() -> Bukkit.getServicesManager().getRegistrations(victim).size()));
            t.put("enabled_again", t.main(() -> {
                Bukkit.getPluginManager().enablePlugin(victim);
                return victim.isEnabled() + " " + Bukkit.getServicesManager().getRegistrations(victim).size();
            }));
            t.ticks(10);
            t.inv("listening_after", (int) api.apply("events") > at);
            t.put("log", log);
            t.put("victim_log", api.apply("log"));
        });

        c.add("api.plugin-load", "執行期從檔案載入新的外掛並啟用，指令可用", t -> {
            File jar = new File(t.plugin.getDataFolder(), "late/VictimLate.jar");
            t.put("exists", jar.isFile());
            Plugin late = t.main(() -> {
                Plugin loaded = Bukkit.getPluginManager().loadPlugin(jar);
                loaded.onLoad();
                Bukkit.getPluginManager().enablePlugin(loaded);
                return loaded;
            });
            t.put("state", t.main(() -> List.of(late.getName(), late.isEnabled(), Bukkit.getPluginManager().getPlugin("VictimLate") == late)));
            t.ticks(10);
            t.inv("listening", (int) SchedulerCases.victim(late).apply("events") > 0);
            t.put("disabled", t.main(() -> {
                Bukkit.getPluginManager().disablePlugin(late);
                return late.isEnabled();
            }));
            t.put("log", SchedulerCases.victim(late).apply("log"));
        });

        c.heavy("api.world-create-unload", "執行期建立世界、放方塊、玩家進出、卸載", t -> {
            List<String> log = t.trace();
            t.on(WorldInitEvent.class, e -> log.add("init " + e.getWorld().getName()));
            t.on(WorldLoadEvent.class, e -> log.add("load " + e.getWorld().getName()));
            t.on(WorldUnloadEvent.class, e -> log.add("unload " + e.getWorld().getName()));
            Player player = Ctx.bot(3, 1);
            World world = t.main(() -> new WorldCreator("compat_flat").type(WorldType.FLAT).generateStructures(false).createWorld());
            Location to = new Location(world, 8.5, SuitePlugin.GROUND + 1, 8.5);
            t.put("created", t.main(() -> List.of(Bukkit.getWorld("compat_flat") == world, Bukkit.getWorlds().contains(world), to.clone().add(0, -1, 0).getBlock().getType())));
            t.put("enter", t.main(() -> {
                SuitePlugin.quiet(world);
                to.clone().add(3, 0, 0).getBlock().setType(Material.GOLD_BLOCK);
                return player.teleport(to) + " " + player.getWorld().getName() + " " + world.getPlayers().size();
            }));
            t.ticks(20);
            t.put("unload_with_player", t.main(() -> Bukkit.unloadWorld(world, false)));
            t.put("leave", t.main(() -> player.teleport(Ctx.home(3, 1)) + " " + world.getPlayers().size()));
            t.ticks(5);
            t.put("unload", t.main(() -> Bukkit.unloadWorld(world, false) + " " + (Bukkit.getWorld("compat_flat") == null) + " " + Bukkit.getWorlds().contains(world)));
            t.put("log", log);
        });

        c.heavy("api.world-save-reload", "卸載並存檔後重新建立同名世界，方塊與箱子內容還在", t -> {
            t.run(() -> {
                World world = new WorldCreator("compat_saved").type(WorldType.FLAT).generateStructures(false).createWorld();
                world.getBlockAt(5, 0, 5).setType(Material.CHEST);
                ((Chest) world.getBlockAt(5, 0, 5).getState()).getInventory().addItem(new ItemStack(Material.DIAMOND, 33));
            });
            t.ticks(5);
            t.put("unload", t.main(() -> Bukkit.unloadWorld("compat_saved", true)));
            t.put("again", t.main(() -> {
                World world = new WorldCreator("compat_saved").type(WorldType.FLAT).generateStructures(false).createWorld();
                String result = world.getBlockAt(5, 0, 5).getType() + " " + EventCases.count(world.getBlockAt(5, 0, 5));
                Bukkit.unloadWorld(world, false);
                return result;
            }));
        });

        c.heavy("api.world-from-event", "在自然發生的事件內建立與卸載世界", t -> t.put("result", t.inEvent(2, () -> {
            World world = new WorldCreator("compat_event").type(WorldType.FLAT).generateStructures(false).createWorld();
            Material ground = world.getBlockAt(0, SuitePlugin.GROUND, 0).getType();
            return ground + " " + Bukkit.unloadWorld(world, false) + " " + (Bukkit.getWorld("compat_event") == null);
        })));

        c.heavy("api.custom-generator", "外掛自訂的區塊產生器", t -> t.put("result", t.main(() -> {
            World world = new WorldCreator("compat_layer").generator(new OneLayer()).createWorld();
            List<Object> out = List.of(world.getHighestBlockYAt(100, 100), world.getBlockAt(100, 64, 100).getType(), world.getBlockAt(100, 63, 100).getType(),
                world.getGenerator() instanceof OneLayer);
            Bukkit.unloadWorld(world, false);
            return out;
        })));

        c.add("api.recipe", "新增配方、合成、移除", t -> t.put("result", t.main(() -> {
            NamespacedKey key = new NamespacedKey(t.plugin, "stick_gem");
            ShapelessRecipe recipe = new ShapelessRecipe(key, new ItemStack(Material.DIAMOND, 2));
            recipe.addIngredient(2, Material.STICK);
            recipe.addIngredient(Material.COAL_BLOCK);
            List<Object> out = new ArrayList<>();
            out.add(Bukkit.addRecipe(recipe));
            ItemStack[] grid = new ItemStack[9];
            java.util.Arrays.fill(grid, new ItemStack(Material.AIR));
            grid[0] = new ItemStack(Material.STICK);
            grid[4] = new ItemStack(Material.STICK);
            grid[8] = new ItemStack(Material.COAL_BLOCK);
            ItemStack made = Bukkit.craftItem(grid.clone(), Ctx.world());
            out.add(made.getType() + "x" + made.getAmount());
            out.add(Bukkit.getRecipe(key) != null);
            out.add(Bukkit.removeRecipe(key));
            out.add(Bukkit.getRecipe(key) == null);
            return out;
        })));

        c.add("api.world-settings", "遊戲規則、時間、天氣、難度、世界邊界改完立刻讀到", t -> {
            World world = Ctx.world();
            t.cleanup(() -> {
                SuitePlugin.quiet(world);
                world.getWorldBorder().reset();
                world.setGameRule(GameRules.KEEP_INVENTORY, false);
            });
            java.util.concurrent.Callable<List<Object>> body = () -> {
                List<Object> out = new ArrayList<>();
                out.add(world.setGameRule(GameRules.KEEP_INVENTORY, true));
                out.add(world.getGameRuleValue(GameRules.KEEP_INVENTORY));
                world.setGameRule(GameRules.KEEP_INVENTORY, false);
                world.setTime(13000);
                out.add(world.getTime());
                world.setTime(6000);
                world.setStorm(true);
                out.add(world.hasStorm());
                world.setStorm(false);
                world.setDifficulty(Difficulty.EASY);
                out.add(world.getDifficulty());
                world.setDifficulty(Difficulty.NORMAL);
                world.getWorldBorder().setSize(1_000_000);
                out.add(world.getWorldBorder().getSize());
                out.add(world.getWorldBorder().isInside(new Location(world, 600_000, 0, 0)));
                world.getWorldBorder().reset();
                return out;
            };
            t.put("in_task", t.main(body));
            t.put("in_event", t.inEvent(5, body));
        });

        c.add("api.player-state", "同步工作修改全部玩家的血量、飽食度、經驗、模式與藥水效果", t -> {
            t.cleanup(() -> Ctx.bots().forEach(p -> {
                p.removePotionEffect(PotionEffectType.HASTE);
                p.setLevel(0);
                p.setHealth(20);
                p.setFoodLevel(20);
            }));
            t.put("result", t.main(() -> {
                int ok = 0;
                for (Player player : Bukkit.getOnlinePlayers()) {
                    player.setHealth(9);
                    player.setFoodLevel(12);
                    player.setLevel(5);
                    player.giveExpLevels(2);
                    player.setGameMode(GameMode.SURVIVAL);
                    boolean effect = player.addPotionEffect(new PotionEffect(PotionEffectType.HASTE, 200, 2));
                    ok += player.getHealth() == 9 && player.getFoodLevel() == 12 && player.getLevel() == 7 && player.getGameMode() == GameMode.SURVIVAL && effect
                        && player.hasPotionEffect(PotionEffectType.HASTE) ? 1 : 0;
                    player.setGameMode(GameMode.CREATIVE);
                }
                return ok;
            }));
        });

        c.add("api.visibility", "hidePlayer 與 showPlayer 立刻反映在 canSee", t -> t.put("result", t.main(() -> {
            Player a = Ctx.bot(4, 0);
            Player b = Ctx.bot(4, 1);
            List<Object> out = new ArrayList<>();
            out.add(a.canSee(b));
            a.hidePlayer(t.plugin, b);
            out.add(a.canSee(b));
            out.add(b.canSee(a));
            a.showPlayer(t.plugin, b);
            out.add(a.canSee(b));
            return out;
        })));

        c.add("api.block-data", "有方向的方塊資料寫入遠方後讀回相同", t -> {
            Block block = t.main(() -> t.temp(t.block(7, 1, 0, 1), Material.OAK_STAIRS));
            t.put("result", t.inEvent(0, () -> {
                Stairs stairs = (Stairs) Material.OAK_STAIRS.createBlockData();
                stairs.setFacing(BlockFace.WEST);
                stairs.setHalf(Stairs.Half.TOP);
                block.setBlockData(stairs);
                return block.getBlockData().equals(stairs) + " " + block.getBlockData().getAsString(true);
            }));
        });

        c.add("api.structure", "把一塊區域存成結構，貼到別的地點", t -> {
            List<Block> made = t.main(() -> List.of(t.temp(t.block(1, 1, 0, 1), Material.GOLD_BLOCK), t.temp(t.block(1, 2, 0, 2), Material.DIAMOND_BLOCK)));
            t.cleanup(() -> {
                t.block(6, 1, 0, 1).setType(Material.AIR);
                t.block(6, 2, 0, 2).setType(Material.AIR);
            });
            t.put("result", t.main(() -> {
                Structure structure = Bukkit.getStructureManager().createStructure();
                structure.fill(made.get(0).getLocation(), new BlockVector(2, 1, 2), false);
                structure.place(t.block(6, 1, 0, 1).getLocation(), false, StructureRotation.NONE, Mirror.NONE, 0, 1, new Random(1));
                return structure.getSize() + " " + t.block(6, 1, 0, 1).getType() + " " + t.block(6, 2, 0, 2).getType();
            }));
        });

        c.add("api.advancement", "授予進度條件，立刻完成並觸發事件", t -> {
            Player player = Ctx.bot(5, 0);
            Advancement advancement = t.main(() -> Bukkit.getAdvancement(NamespacedKey.minecraft("story/smelt_iron")));
            AtomicInteger events = new AtomicInteger();
            t.on(PlayerAdvancementDoneEvent.class, e -> events.addAndGet(e.getAdvancement().getKey().equals(advancement.getKey()) ? 1 : 0));
            t.put("result", t.main(() -> {
                var progress = player.getAdvancementProgress(advancement);
                boolean before = progress.isDone();
                for (String criterion : List.copyOf(progress.getRemainingCriteria())) {
                    progress.awardCriteria(criterion);
                }
                boolean after = player.getAdvancementProgress(advancement).isDone();
                for (String criterion : List.copyOf(progress.getAwardedCriteria())) {
                    progress.revokeCriteria(criterion);
                }
                return before + " " + after + " " + player.getAdvancementProgress(advancement).isDone();
            }));
            t.put("events", events.get());
        });

        c.add("api.broadcast", "廣播的收件人數與玩家訊息", t -> t.put("result", t.main(() -> List.of(Bukkit.broadcastMessage("compat broadcast"),
            Bukkit.broadcast(Component.text("compat admin"), "compat.special")))));

        c.add("api.server-info", "TPS、世界清單、停止狀態等查詢不出錯", t -> t.put("result", t.main(() -> List.of(Bukkit.getTPS().length, Bukkit.getTPS()[0] > 0,
            Bukkit.getAverageTickTime() >= 0, Bukkit.isStopping(), Bukkit.getWorlds().stream().map(w -> w.getEnvironment().name()).toList(), Bukkit.getServerTickManager().isRunningNormally()))));

        c.add("api.entity-in-event-map", "以玩家與實體當作 HashMap 的鍵，換地點後仍找得到", t -> {
            Map<Object, String> map = new java.util.HashMap<>();
            Player player = Ctx.bot(0, 1);
            Cow cow = t.main(() -> t.still(t.spot(0), Cow.class));
            t.cleanup(cow::remove);
            t.runInEvent(0, () -> {
                map.put(player, "player");
                map.put(cow, "cow");
            });
            t.run(() -> {
                player.teleport(t.spot(5));
                cow.teleport(t.spot(5));
            });
            t.put("found", t.inEvent(5, () -> {
                List<Object> out = new ArrayList<>();
                out.add(map.get(Bukkit.getPlayerExact(player.getName())));
                for (Cow near : t.spot(5).getNearbyEntitiesByType(Cow.class, 2)) {
                    out.add(map.get(near));
                }
                return out;
            }));
        });
    }
}
