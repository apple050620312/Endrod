package lightcone.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandException;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/** 指令。原版指令一律在執行後的下一行檢查效果。 */
final class CommandCases {
    private CommandCases() {
    }

    private static boolean console(String command) {
        return Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
    }

    /** 指令丟例外時記下類別，讓同一個情境的其他檢查繼續進行。 */
    private static Object attempt(String command) {
        try {
            return console(command);
        } catch (CommandException e) {
            return "CommandException<" + (e.getCause() == null ? "none" : e.getCause().getClass().getSimpleName()) + ">";
        }
    }

    /** 還沒有的物件讀到 null，而不是丟 NullPointerException。 */
    private static <T> Object read(T from, java.util.function.Function<T, Object> value) {
        return from == null ? null : value.apply(from);
    }

    private static Object score(Scoreboard board, String objective, String entry) {
        return read(board.getObjective(objective), o -> o.getScore(entry).getScore());
    }

    private static String xyz(Location l) {
        return l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }

    static void add(Catalog c) {
        c.add("cmd.plugin-command", "由外掛以主控台身分執行外掛指令：參數、別名、回傳值與執行緒", t -> {
            List<String> log = t.trace();
            t.plugin.hook("compatecho", (sender, label, args) -> log.add(label + " " + List.of(args) + " console=" + (sender instanceof ConsoleCommandSender)
                + " primary=" + Bukkit.isPrimaryThread()));
            t.put("returned", t.main(() -> List.of(console("compatecho a  b"), console("cecho"), console("compatsuite:compatecho x"))));
            t.put("log", log);
        });

        c.add("cmd.returns-false", "處理函式回傳 false、指令不存在時 dispatchCommand 的回傳值", t -> {
            t.plugin.hook("compatfalse", (sender, label, args) -> false);
            t.put("returned", t.main(() -> List.of(console("compatfalse"), console("compat_no_such_command"))));
        });

        c.add("cmd.throws", "處理函式丟例外時 dispatchCommand 的行為", t -> {
            t.plugin.hook("compatthrow", (sender, label, args) -> {
                throw new IllegalArgumentException("測試用的例外");
            });
            t.put("thrown", t.main(() -> {
                try {
                    return "returned " + console("compatthrow");
                } catch (CommandException e) {
                    return "CommandException<" + (e.getCause() == null ? "null" : e.getCause().getClass().getSimpleName()) + ">";
                }
            }));
        });

        c.add("cmd.from-player", "玩家執行外掛指令，處理函式把自己傳到遠方", t -> {
            Player player = Ctx.bot(0, 1);
            Location to = t.remote(0);
            List<String> log = t.trace();
            t.plugin.hook("compatact", (sender, label, args) -> {
                Player self = (Player) sender;
                log.add(self.teleport(to) + " " + (self.getLocation().distance(to) < 0.01));
                return true;
            });
            t.put("returned", t.main(() -> player.performCommand("compatact") + " " + (player.getLocation().distance(to) < 0.01)));
            t.put("log", log);
        });

        c.add("cmd.permission", "沒有權限時處理函式不會執行，加上附加權限後可以", t -> {
            Player player = Ctx.bot(1, 0);
            List<String> log = t.trace();
            t.plugin.hook("compatperm", (sender, label, args) -> log.add("ran " + args[0]));
            t.put("returned", t.main(() -> {
                boolean denied = player.performCommand("compatperm denied");
                PermissionAttachment attachment = player.addAttachment(t.plugin, "compat.special", true);
                boolean allowed = player.performCommand("compatperm allowed");
                player.removeAttachment(attachment);
                boolean again = player.performCommand("compatperm again");
                return List.of(denied, allowed, again, console("compatperm console"));
            }));
            t.put("log", log);
        });

        c.add("cmd.tab-complete", "外掛與原版指令的補全結果", t -> {
            t.put("plugin", t.main(() -> Bukkit.getCommandMap().tabComplete(Bukkit.getConsoleSender(), "compatecho al")));
            t.put("second_argument", t.main(() -> Bukkit.getCommandMap().tabComplete(Bukkit.getConsoleSender(), "compatecho x ")));
            t.put("vanilla", t.main(() -> Bukkit.getCommandMap().tabComplete(Bukkit.getConsoleSender(), "minecraft:gamemode cre")));
        });

        c.add("cmd.nested", "指令處理函式內再執行其他指令：回傳值、巢狀指令生效的時機、最外層結束後的結果", t -> {
            List<String> log = t.trace();
            t.plugin.hook("compatecho", (sender, label, args) -> log.add("echo " + args[0]));
            t.plugin.hook("compatnest", (sender, label, args) -> {
                log.add("begin");
                log.add("inner=" + Bukkit.dispatchCommand(sender, "compatecho one"));
                log.add("vanilla=" + console("minecraft:setblock " + xyz(t.spot(2)) + " minecraft:gold_block"));
                log.add("block=" + t.spot(2).getBlock().getType());
                return true;
            });
            t.cleanup(() -> t.spot(2).getBlock().setType(Material.AIR));
            t.put("returned", t.main(() -> console("compatnest") + " " + t.spot(2).getBlock().getType()));
            t.put("log", log);
        });

        c.add("cmd.from-event", "事件處理函式執行指令，改別的地點並立刻讀回", t -> {
            Location at = t.main(() -> t.spot(6));
            t.cleanup(() -> at.getBlock().setType(Material.AIR));
            t.put("vanilla", t.inEvent(1, () -> console("minecraft:setblock " + xyz(at) + " minecraft:diamond_block") + " " + at.getBlock().getType()));
            t.plugin.hook("compatact", (sender, label, args) -> {
                at.getBlock().setType(Material.EMERALD_BLOCK);
                return true;
            });
            t.put("plugin", t.inEvent(3, () -> console("compatact") + " " + at.getBlock().getType()));
        });

        c.add("cmd.dynamic-register", "執行期把指令加入 CommandMap，可以執行與查詢", t -> {
            List<String> log = t.trace();
            Command command = new Command("compatdynamic") {
                @Override
                public boolean execute(CommandSender sender, String label, String[] args) {
                    log.add(label + " " + List.of(args));
                    return true;
                }
            };
            t.cleanup(() -> {
                command.unregister(Bukkit.getCommandMap());
                Bukkit.getCommandMap().getKnownCommands().values().removeIf(x -> x == command);
            });
            t.put("registered", t.main(() -> List.of(Bukkit.getCommandMap().register("compat", command), Bukkit.getCommandMap().getCommand("compatdynamic") == command,
                console("compatdynamic 1 2"), console("compat:compatdynamic 3"))));
            t.put("log", log);
        });

        c.add("cmd.brigadier", "以 Paper 的 Commands API 註冊的指令：正常參數、超出範圍的參數", t -> {
            int before = t.plugin.brigadier.get();
            t.put("valid", t.main(() -> console("compatbrig 5")));
            t.put("added", t.plugin.brigadier.get() - before);
            t.put("out_of_range", t.main(() -> {
                try {
                    return "returned " + console("compatbrig 99");
                } catch (CommandException e) {
                    return "CommandException<" + (e.getCause() == null ? "none" : e.getCause().getClass().getSimpleName()) + ">";
                }
            }));
            t.put("added_after", t.plugin.brigadier.get() - before);
        });

        c.add("cmd.vanilla-blocks", "setblock、fill、clone", t -> {
            Location a = t.main(() -> t.spot(4));
            t.cleanup(() -> {
                for (int dx = 0; dx < 5; dx++) {
                    for (int dy = 0; dy < 4; dy++) {
                        for (int dz = 0; dz < 3; dz++) {
                            a.clone().add(dx, dy, dz).getBlock().setType(Material.AIR, false);
                        }
                    }
                }
            });
            t.put("setblock", t.main(() -> console("minecraft:setblock " + xyz(a) + " minecraft:stone") + " " + a.getBlock().getType()));
            t.put("fill", t.main(() -> console("minecraft:fill " + xyz(a) + " " + xyz(a.clone().add(2, 1, 2)) + " minecraft:oak_planks") + " " + solid(a, Material.OAK_PLANKS)));
            t.put("clone", t.main(() -> console("minecraft:clone " + xyz(a) + " " + xyz(a.clone().add(0, 1, 2)) + " " + xyz(a.clone().add(4, 0, 0))) + " " + solid(a, Material.OAK_PLANKS)));
        });

        c.add("cmd.vanilla-entities", "summon、選擇器、tag、data merge、kill", t -> {
            Location at = t.main(() -> t.spot(5));
            t.cleanup(() -> t.sweep(at, 5));
            t.put("summon", t.main(() -> console("minecraft:summon minecraft:armor_stand " + xyz(at) + " {Tags:[\"compat_cmd\"]}") + " "
                + at.getNearbyEntitiesByType(ArmorStand.class, 3).size()));
            t.put("selector", t.main(() -> Bukkit.selectEntities(Bukkit.getConsoleSender(), "@e[tag=compat_cmd]").size()));
            t.put("data", t.main(() -> console("minecraft:data merge entity @e[tag=compat_cmd,limit=1] {Invisible:1b}") + " "
                + at.getNearbyEntitiesByType(ArmorStand.class, 3).iterator().next().isInvisible()));
            t.put("tag", t.main(() -> console("minecraft:tag @e[tag=compat_cmd] add compat_two") + " "
                + at.getNearbyEntitiesByType(ArmorStand.class, 3).iterator().next().getScoreboardTags().contains("compat_two")));
            t.put("kill", t.main(() -> console("minecraft:kill @e[tag=compat_two]")));
            t.ticks(25);
            t.put("left", t.main(() -> at.getNearbyEntitiesByType(ArmorStand.class, 3).size()));
        });

        c.add("cmd.vanilla-player", "give、clear、effect、experience、gamemode、enchant 對遠方玩家立刻生效", t -> {
            Player player = Ctx.bot(3, 0);
            String name = player.getName();
            t.cleanup(() -> {
                player.setLevel(0);
                player.setGameMode(GameMode.CREATIVE);
                player.removePotionEffect(PotionEffectType.SPEED);
                player.getInventory().clear();
            });
            t.put("give", t.main(() -> console("minecraft:give " + name + " minecraft:diamond 12") + " " + player.getInventory().contains(Material.DIAMOND, 12)));
            t.put("clear", t.main(() -> console("minecraft:clear " + name) + " " + player.getInventory().isEmpty()));
            t.put("effect", t.main(() -> console("minecraft:effect give " + name + " minecraft:speed 30 1") + " " + read(player.getPotionEffect(PotionEffectType.SPEED), e -> e.getAmplifier())));
            t.put("experience", t.main(() -> console("minecraft:experience add " + name + " 4 levels") + " " + player.getLevel()));
            t.put("gamemode", t.main(() -> console("minecraft:gamemode survival " + name) + " " + player.getGameMode()));
            t.put("enchant", t.main(() -> {
                player.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
                return console("minecraft:enchant " + name + " minecraft:sharpness 3") + " "
                    + player.getInventory().getItemInMainHand().getEnchantmentLevel(org.bukkit.enchantments.Enchantment.SHARPNESS);
            }));
        });

        c.add("cmd.vanilla-teleport", "tp 指令傳送玩家與實體，下一行就在目的地", t -> {
            Player player = Ctx.bot(4, 1);
            Location to = t.remote(0);
            t.put("player", t.main(() -> console("minecraft:tp " + player.getName() + " " + to.getX() + " " + to.getY() + " " + to.getZ())
                + " " + (player.getLocation().distance(to) < 0.01)));
            t.ticks(10);
            t.put("to_player", t.main(() -> console("minecraft:tp " + player.getName() + " " + Ctx.bot(5, 0).getName())
                + " " + (player.getLocation().distance(Ctx.bot(5, 0).getLocation()) < 0.01)));
            Cow cow = t.main(() -> t.still(t.spot(1), Cow.class));
            t.cleanup(cow::remove);
            t.put("entity", t.main(() -> console("minecraft:tp " + cow.getUniqueId() + " " + xyz(t.spot(7))) + " " + (cow.getLocation().distance(t.spot(7)) < 1.5)));
        });

        c.add("cmd.vanilla-scoreboard", "scoreboard 與 team 指令，API 立刻讀到結果", t -> {
            Scoreboard board = t.main(() -> Bukkit.getScoreboardManager().getMainScoreboard());
            t.cleanup(() -> {
                Objective objective = board.getObjective("compat_obj");
                if (objective != null) {
                    objective.unregister();
                }
                Team team = board.getTeam("compat_team");
                if (team != null) {
                    team.unregister();
                }
            });
            t.put("objective", t.main(() -> console("minecraft:scoreboard objectives add compat_obj dummy") + " " + (board.getObjective("compat_obj") != null)));
            t.put("score", t.main(() -> List.of(console("minecraft:scoreboard players set tester compat_obj 5"), console("minecraft:scoreboard players add tester compat_obj 3"),
                String.valueOf(score(board, "compat_obj", "tester")))));
            t.put("team", t.main(() -> List.of(console("minecraft:team add compat_team"), console("minecraft:team join compat_team " + Ctx.bot(0, 0).getName()),
                String.valueOf(read(board.getTeam("compat_team"), Team::getEntries)))));
            t.put("remove", t.main(() -> console("minecraft:scoreboard objectives remove compat_obj") + " " + (board.getObjective("compat_obj") == null)));
        });

        c.add("cmd.vanilla-execute", "execute 的 as、at、if block、store", t -> {
            Player player = Ctx.bot(2, 0);
            Scoreboard board = t.main(() -> Bukkit.getScoreboardManager().getMainScoreboard());
            t.cleanup(() -> {
                player.getLocation().add(0, 3, 0).getBlock().setType(Material.AIR);
                Objective objective = board.getObjective("compat_exec");
                if (objective != null) {
                    objective.unregister();
                }
            });
            t.put("result", t.main(() -> {
                board.registerNewObjective("compat_exec", org.bukkit.scoreboard.Criteria.DUMMY, net.kyori.adventure.text.Component.text("x"));
                Object placed = attempt("minecraft:execute as " + player.getName() + " at @s run setblock ~ ~3 ~ minecraft:glass");
                Object matched = attempt("minecraft:execute at " + player.getName() + " if block ~ ~3 ~ minecraft:glass store result score hit compat_exec run data get entity " + player.getName() + " Pos[1]");
                return List.of(placed, matched, player.getLocation().add(0, 3, 0).getBlock().getType(), String.valueOf(score(board, "compat_exec", "hit")));
            }));
        });

        c.add("cmd.vanilla-world", "time、weather、gamerule、difficulty、forceload、worldborder", t -> {
            World world = Ctx.world();
            Location far = t.remote(0);
            int x = far.getBlockX() >> 4;
            int z = far.getBlockZ() >> 4;
            t.cleanup(() -> {
                SuitePlugin.quiet(world);
                world.setGameRule(GameRules.KEEP_INVENTORY, false);
                world.getWorldBorder().reset();
                world.setChunkForceLoaded(x, z, false);
            });
            t.put("time", t.main(() -> console("minecraft:time set 1000") + " " + world.getTime()));
            t.put("weather", t.main(() -> console("minecraft:weather rain") + " " + world.hasStorm()));
            t.put("gamerule", t.main(() -> console("minecraft:gamerule minecraft:keep_inventory true") + " " + world.getGameRuleValue(GameRules.KEEP_INVENTORY)));
            t.put("difficulty", t.main(() -> console("minecraft:difficulty hard") + " " + world.getDifficulty()));
            t.put("forceload", t.main(() -> console("minecraft:forceload add " + far.getBlockX() + " " + far.getBlockZ()) + " " + world.isChunkForceLoaded(x, z)));
            t.put("worldborder", t.main(() -> console("minecraft:worldborder set 5000000") + " " + world.getWorldBorder().getSize()));
        });

        c.add("cmd.vanilla-bossbar", "bossbar 指令與 API 看到同一個 Boss Bar", t -> {
            NamespacedKey key = new NamespacedKey("compat", "bar");
            t.cleanup(() -> Bukkit.removeBossBar(key));
            t.put("result", t.main(() -> List.of(console("minecraft:bossbar add compat:bar \"Bar\""), console("minecraft:bossbar set compat:bar value 40"),
                console("minecraft:bossbar set compat:bar players " + Ctx.bot(6, 0).getName()), String.valueOf(read(Bukkit.getBossBar(key), b -> b.getProgress() + " " + b.getPlayers().size())))));
            t.put("removed", t.main(() -> console("minecraft:bossbar remove compat:bar") + " " + (Bukkit.getBossBar(key) == null)));
        });

        c.add("cmd.vanilla-eventually", "同步工作執行原版指令，二十個 tick 後再檢查效果；只看有沒有生效，不看時機", t -> {
            Location at = t.main(() -> t.spot(6));
            Player player = Ctx.bot(3, 0);
            Player moved = Ctx.bot(6, 1);
            World world = Ctx.world();
            NamespacedKey key = new NamespacedKey("compat", "late");
            Scoreboard board = t.main(() -> Bukkit.getScoreboardManager().getMainScoreboard());
            t.cleanup(() -> {
                at.getBlock().setType(Material.AIR);
                t.sweep(at, 5);
                player.setLevel(0);
                player.removePotionEffect(PotionEffectType.SPEED);
                player.getInventory().clear();
                Objective objective = board.getObjective("compat_late");
                if (objective != null) {
                    objective.unregister();
                }
                Bukkit.removeBossBar(key);
                world.getWorldBorder().reset();
                SuitePlugin.quiet(world);
            });
            t.put("returned", t.main(() -> {
                List<Object> out = new ArrayList<>();
                for (String command : List.of("setblock " + xyz(at) + " minecraft:stone", "summon minecraft:armor_stand " + xyz(at.clone().add(2, 0, 0)),
                    "give " + player.getName() + " minecraft:diamond 12", "effect give " + player.getName() + " minecraft:speed 30 1",
                    "experience add " + player.getName() + " 4 levels", "tp " + moved.getName() + " " + at.getX() + " " + (at.getY() + 1) + " " + at.getZ(),
                    "scoreboard objectives add compat_late dummy", "scoreboard players set tester compat_late 5",
                    "bossbar add compat:late \"Late\"", "bossbar set compat:late value 40",
                    "time set 1000", "weather rain", "worldborder set 5000000")) {
                    out.add(attempt("minecraft:" + command));
                }
                return out;
            }));
            t.ticks(20);
            t.put("block", t.main(() -> at.getBlock().getType()));
            t.put("summoned", t.main(() -> at.getNearbyEntitiesByType(ArmorStand.class, 3).size()));
            t.put("player", t.main(() -> List.of(player.getInventory().contains(Material.DIAMOND, 12),
                String.valueOf(read(player.getPotionEffect(PotionEffectType.SPEED), e -> e.getAmplifier())), player.getLevel())));
            t.put("moved", t.main(() -> moved.getLocation().distance(at.clone().add(0, 1, 0)) < 0.01));
            t.put("score", t.main(() -> String.valueOf(score(board, "compat_late", "tester"))));
            t.put("bossbar", t.main(() -> String.valueOf(read(Bukkit.getBossBar(key), b -> b.getProgress()))));
            t.put("world", t.main(() -> List.of(world.getTime(), world.hasStorm(), world.getWorldBorder().getSize())));
        });

        c.add("cmd.player-as-operator", "管理員玩家執行原版指令，取消管理員後失效", t -> {
            Player player = Ctx.bot(5, 0);
            Block block = t.main(() -> t.block(5, 1, 0, 1));
            t.cleanup(() -> {
                player.setOp(false);
                block.setType(Material.AIR);
            });
            t.put("result", t.main(() -> {
                String set = "minecraft:setblock " + xyz(block.getLocation());
                player.performCommand(set + " minecraft:stone");
                Material asNormal = block.getType();
                player.setOp(true);
                player.performCommand(set + " minecraft:bricks");
                Material asOperator = block.getType();
                player.setOp(false);
                player.performCommand(set + " minecraft:glass");
                return Map.of("a", asNormal, "b", asOperator, "c", block.getType()).entrySet().stream().sorted(Map.Entry.comparingByKey()).map(Object::toString).toList();
            }));
        });

        c.add("cmd.all-sites", "一個指令改變全部地點，回傳後都已完成", t -> {
            List<Block> blocks = new ArrayList<>();
            t.cleanup(() -> blocks.forEach(b -> b.setType(Material.AIR)));
            t.plugin.hook("compatact", (sender, label, args) -> {
                for (int site = 0; site < Ctx.sites(); site++) {
                    Block block = t.block(site, 1, 0, 1);
                    block.setType(Material.COPPER_BLOCK);
                    blocks.add(block);
                }
                return true;
            });
            t.put("result", t.main(() -> console("compatact") + " " + blocks.stream().filter(b -> b.getType() == Material.COPPER_BLOCK).count()));
        });
    }

    private static int solid(Location a, Material type) {
        int found = 0;
        for (int dx = 0; dx < 6; dx++) {
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = 0; dz < 4; dz++) {
                    found += a.clone().add(dx, dy, dz).getBlock().getType() == type ? 1 : 0;
                }
            }
        }
        return found;
    }
}
