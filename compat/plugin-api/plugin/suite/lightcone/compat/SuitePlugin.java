package lightcone.compat;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import lightcone.compat.helper.HelperPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 測試外掛本體：布置地點、依序執行情境、寫出結果。
 * 依序執行的迴圈在外掛自己的執行緒上，單一情境卡住時仍能記錄逾時並繼續下一個。
 */
public final class SuitePlugin extends JavaPlugin implements Listener {
    static final int SITES = 8;
    /** 預設超平坦世界的草地高度。 */
    static final int GROUND = -61;
    private static final int CLOCKS = 12;

    @FunctionalInterface
    interface Hook {
        boolean run(CommandSender sender, String label, String[] args) throws Exception;
    }

    private final List<Queue<Runnable>> pulses = new ArrayList<>();
    private final Map<String, Consumer<PlayerMoveEvent>> moves = new ConcurrentHashMap<>();
    private final Map<String, Hook> hooks = new ConcurrentHashMap<>();
    final CompletableFuture<ServerLoadEvent.LoadType> loaded = new CompletableFuture<>();
    final List<String> lifecycle = new ArrayList<>();
    final AtomicInteger brigadier = new AtomicInteger();
    /** 並行檢查的自我測試：故意不排隊，用來確認情境抓得到錯誤。 */
    boolean chaos;
    int bots;

    /** 布置環境時失敗、但不妨礙情境執行的項目。 */
    private final List<String> warnings = java.util.Collections.synchronizedList(new ArrayList<>());
    private Results results;
    private Thread driver;
    private volatile boolean stopping;
    private volatile boolean finished;

    private final AtomicInteger joins = new AtomicInteger();
    private final Map<String, Integer> joinStates = new java.util.concurrent.ConcurrentSkipListMap<>();
    private final AtomicInteger quits = new AtomicInteger();
    private final Map<String, Integer> quitStates = new java.util.concurrent.ConcurrentSkipListMap<>();
    private volatile Ctx mark;

    @Override
    public void onLoad() {
        lifecycle.add("load primary=" + Bukkit.isPrimaryThread() + " worlds=" + Bukkit.getWorlds().size());
    }

    @Override
    public void onEnable() {
        lifecycle.add("enable primary=" + Bukkit.isPrimaryThread() + " worlds>0=" + !Bukkit.getWorlds().isEmpty()
            + " helper=" + Bukkit.getPluginManager().isPluginEnabled("CompatHelper"));
        for (int i = 0; i < SITES; i++) {
            pulses.add(new ConcurrentLinkedQueue<>());
        }
        Properties settings = new Properties();
        Path file = getDataFolder().toPath().resolve("suite.properties");
        String suite;
        try {
            if (Files.exists(file)) {
                try (var in = Files.newBufferedReader(file)) {
                    settings.load(in);
                }
            }
            results = new Results(getDataFolder().toPath().resolve("results.jsonl"));
            try (var in = getResource("suite-hash.txt")) {
                suite = in == null ? "" : new String(in.readAllBytes()).trim();
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        bots = Integer.parseInt(settings.getProperty("bots", String.valueOf(2 * SITES)));
        chaos = Boolean.parseBoolean(settings.getProperty("chaos", "false"));
        Pattern only = Pattern.compile(settings.getProperty("only", ""));

        getServer().getPluginManager().registerEvents(this, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> event.registrar().register(
            Commands.literal("compatbrig").then(Commands.argument("amount", IntegerArgumentType.integer(1, 64)).executes(context -> {
                int amount = IntegerArgumentType.getInteger(context, "amount");
                brigadier.addAndGet(Bukkit.isPrimaryThread() ? amount : 1000);
                return amount;
            })).build()));

        List<Scenario> all = Catalog.all();
        List<String> ids = new ArrayList<>();
        all.forEach(s -> ids.add(s.id()));
        ids.addAll(Catalog.PASSIVE.keySet());
        results.write("type", "plan", "format", 1, "suite", suite, "server", Bukkit.getName(), "version", Bukkit.getVersion(),
            "only", only.pattern(), "chaos", chaos, "scenarios", ids);

        driver = new Thread(() -> drive(all, only), "compat-driver");
        driver.setDaemon(true);
        driver.start();
    }

    @Override
    public void onDisable() {
        stopping = true;
        driver.interrupt();
        if (quits.get() > 0) {
            Ctx quit = new Ctx(this, "life.quit-event", 0, 1000);
            quit.put("quits", quits.get());
            quit.put("seen", quitStates);
            record(quit, "ok", null);
        }
        Ctx received = mark;
        if (received != null) {
            record(received, "ok", null);
        }
        Ctx disable = new Ctx(this, "life.disable", 0, 1000);
        disable.put("primary", Bukkit.isPrimaryThread());
        disable.put("enabled", isEnabled());
        disable.put("schedule", Ctx.thrown(() -> Bukkit.getScheduler().runTask(this, () -> { })));
        disable.put("world_readable", Ctx.site(0).add(0, -1, 0).getBlock().getType());
        record(disable, "ok", null);
        results.write("type", "disable", "finished", finished);
    }

    // ---- 執行 ----

    private void drive(List<Scenario> all, Pattern only) {
        try {
            loaded.get(300, TimeUnit.SECONDS);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(300);
            while (Bukkit.getOnlinePlayers().size() < bots) {
                if (System.nanoTime() > end) {
                    throw new TimeoutException("只有 " + Bukkit.getOnlinePlayers().size() + " 位模擬玩家上線");
                }
                Thread.sleep(100);
            }
            setup();
        } catch (Throwable e) {
            results.write("type", "setup", "ok", false, "error", e.toString());
            getLogger().log(java.util.logging.Level.SEVERE, "無法布置測試環境", e);
            return;
        }
        results.write("type", "setup", "ok", true, "warnings", warnings, "nudge", String.valueOf(nudge));
        int number = 0;
        int ran = 0;
        for (Scenario scenario : all) {
            number++;
            if (stopping) {
                return;
            }
            if (!only.matcher(scenario.id()).find()) {
                continue;
            }
            goHome();
            results.write("type", "start", "id", scenario.id());
            // 讓伺服器紀錄裡的錯誤對得上情境
            getLogger().info("COMPAT 開始 " + scenario.id());
            long began = System.nanoTime();
            Ctx t = new Ctx(this, scenario.id(), number, scenario.limitMs());
            String status = "ok";
            Throwable error = null;
            try {
                scenario.body().run(t);
            } catch (TimeoutException e) {
                status = "timeout";
                error = e;
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                status = "exception";
                error = e;
            }
            if (stopping) {
                return;
            }
            t.close();
            hooks.clear();
            t.info("ms", (System.nanoTime() - began) / 1_000_000);
            record(t, status, error);
            ran++;
        }
        finished = true;
        results.write("type", "end", "ran", ran);
        getLogger().info("COMPAT 情境全部執行完畢，共 " + ran + " 個");
    }

    private void record(Ctx t, String status, Throwable error) {
        String detail = null;
        if (error != null) {
            detail = describe(error);
        }
        results.write("type", "result", "id", t.id, "status", status, "error", detail,
            "values", t.values(), "invariants", t.invariants(), "info", t.info());
    }

    /** 例外與原因，各附前幾層堆疊。訊息過長時截斷。 */
    static String describe(Throwable error) {
        StringBuilder out = new StringBuilder();
        for (int depth = 0; error != null && depth < 4; depth++, error = error.getCause()) {
            String head = error.toString();
            out.append(depth == 0 ? "" : " || Caused by: ").append(head.length() > 300 ? head.substring(0, 300) + "…" : head);
            StackTraceElement[] stack = error.getStackTrace();
            for (int i = 0; i < Math.min(12, stack.length); i++) {
                out.append(" | ").append(stack[i]);
            }
        }
        return out.toString();
    }

    private void setup() throws Exception {
        Ctx t = new Ctx(this, "setup", 0, 240_000);
        t.ticks(20);
        t.run(() -> {
            for (World world : Bukkit.getWorlds()) {
                try {
                    quiet(world);
                } catch (RuntimeException e) {
                    warnings.add(world.getName() + " " + e);
                }
            }
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.setGameMode(GameMode.CREATIVE);
                player.getInventory().clear();
            }
        });
        for (int index = 0; index < 2; index++) {
            for (int site = 0; site < SITES; site++) {
                Player player = Ctx.bot(site, index);
                Location to = Ctx.home(site, index);
                t.run(() -> move(player, to));
            }
        }
        t.ticks(60);
        t.run(() -> {
            for (int site = 0; site < SITES; site++) {
                for (int i = 0; i < CLOCKS; i++) {
                    clock(Ctx.site(site).add(10, 0, -12 + 2 * i));
                }
            }
        });
        for (int site = 0; site < SITES; site++) {
            t.runInEvent(site, () -> { });
        }
        chooseNudge(t);
    }

    /** 找出這個伺服器上能讓靜止的玩家產生移動事件的方法。這是布置，不是測試項目。 */
    private void chooseNudge(Ctx t) throws Exception {
        Player player = Ctx.bot(0, 0);
        Nudge drifting = null;
        for (Nudge way : Nudge.values()) {
            CompletableFuture<Void> seen = new CompletableFuture<>();
            onNextMove(player, event -> seen.complete(null));
            try {
                Location before = t.main(player::getLocation);
                t.run(() -> nudge(player, way));
                boolean moved = t.until(20, seen::isDone);
                double drift = t.main(() -> player.getLocation().distance(before));
                getLogger().info("移動事件的觸發方法 " + way + "：觸發=" + moved + "，位移=" + drift);
                if (moved && drift < 0.01) {
                    nudge = way;
                    return;
                }
                if (moved && drifting == null) {
                    drifting = way;
                }
            } catch (TimeoutException e) {
                throw e;
            } catch (Exception e) {
                getLogger().warning("移動事件的觸發方法 " + way + " 無法使用：" + e);
            } finally {
                moves.remove(player.getName());
                t.ticks(5);
            }
        }
        if (drifting != null) {
            nudge = drifting;
            warnings.add("觸發移動事件時玩家會偏離原位，和位置有關的移動情境不可靠");
        }
    }

    /** 關掉會干擾結果的自然變化。任何一項失敗都丟出例外。 */
    static void quiet(World world) {
        for (var rule : List.of(GameRules.SPAWN_MOBS, GameRules.SPAWN_PATROLS, GameRules.SPAWN_PHANTOMS, GameRules.SPAWN_WANDERING_TRADERS,
            GameRules.SPAWN_WARDENS, GameRules.ADVANCE_TIME, GameRules.ADVANCE_WEATHER, GameRules.SEND_COMMAND_FEEDBACK, GameRules.LOG_ADMIN_COMMANDS,
            GameRules.SHOW_ADVANCEMENT_MESSAGES, GameRules.SHOW_DEATH_MESSAGES)) {
            world.setGameRule(rule, false);
        }
        world.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        world.setDifficulty(Difficulty.NORMAL);
        // 地獄與終界沒有自己的時鐘，設定時間會丟例外
        if (world.getEnvironment() == World.Environment.NORMAL) {
            world.setTime(6000);
            world.setStorm(false);
        }
    }

    /** 兩個互相觀察的偵測器會一直交替，每次切換都由方塊 tick 觸發 BlockRedstoneEvent。 */
    private static void clock(Location at) {
        var left = at.getBlock();
        var right = left.getRelative(BlockFace.EAST);
        for (var pair : List.of(Map.entry(left, BlockFace.EAST), Map.entry(right, BlockFace.WEST))) {
            Directional data = (Directional) Material.OBSERVER.createBlockData();
            data.setFacing(pair.getValue());
            pair.getKey().setBlockData(data, true);
        }
    }

    /**
     * 布置用的傳送。同步傳送本身有獨立的情境在測；這裡不支援時改用非同步版本，
     * 其他情境才有機會執行，不會全部跟著失敗。
     */
    private static void move(Player player, Location to) {
        try {
            player.teleport(to);
        } catch (UnsupportedOperationException e) {
            player.teleportAsync(to);
        }
    }

    private void goHome() {
        Ctx t = new Ctx(this, "home", 0, 20_000);
        try {
            boolean moved = t.main(() -> {
                boolean any = false;
                for (int index = 0; index < 2; index++) {
                    for (int site = 0; site < SITES; site++) {
                        Player player = Ctx.bot(site, index);
                        Location home = Ctx.home(site, index);
                        Location now = player.getLocation();
                        if (player.isDead() || player.isInsideVehicle() || now.getWorld() != home.getWorld() || now.distanceSquared(home) > 0.01) {
                            if (player.isDead()) {
                                player.spigot().respawn();
                            }
                            player.leaveVehicle();
                            move(player, home);
                            any = true;
                        }
                        player.setGameMode(GameMode.CREATIVE);
                        player.getInventory().clear();
                    }
                }
                return any;
            });
            if (moved) {
                t.ticks(20);
            }
        } catch (Exception e) {
            getLogger().warning("無法把模擬玩家送回原位：" + e);
        }
    }

    // ---- 事件入口 ----

    void pulse(int site, Runnable body) {
        pulses.get(site).add(body);
    }

    void onNextMove(Player player, Consumer<PlayerMoveEvent> body) {
        moves.put(player.getName(), body);
    }

    /** 觸發移動事件的方法，依序嘗試。 */
    enum Nudge { TP_COMMAND, RELATIVE_FLAGS, DISMOUNT }

    private volatile Nudge nudge;

    /**
     * 讓站著不動的客戶端產生一次真正的 PlayerMoveEvent：伺服器先轉動玩家，再用保留角度的相對傳送同步位置。
     * 客戶端不知道自己被轉過，下一個位置封包帶著原本的角度，伺服器就會判定玩家轉身。
     */
    void nudge(Player player) {
        if (nudge == null) {
            throw new IllegalStateException("這個伺服器上沒有方法能讓靜止的模擬玩家產生移動事件");
        }
        nudge(player, nudge);
    }

    boolean canNudge() {
        return nudge != null;
    }

    @SuppressWarnings("removal")
    private static void nudge(Player player, Nudge way) {
        Location at = player.getLocation();
        if (way == Nudge.DISMOUNT) {
            // 下坐騎時會落在坐騎的西側一格，所以坐騎放在東側一格，玩家會回到原位
            Location beside = at.clone().add(1, 0, 0);
            beside.setRotation(0, 0);
            org.bukkit.entity.Pig pig = at.getWorld().spawn(beside, org.bukkit.entity.Pig.class);
            pig.addPassenger(player);
            player.setRotation(at.getYaw() + 90, at.getPitch());
            player.leaveVehicle();
            pig.remove();
            return;
        }
        player.setRotation(at.getYaw() + 90, at.getPitch());
        if (way == Nudge.RELATIVE_FLAGS) {
            // 相對角度的傳送要給零，代表不改變
            Location to = at.clone();
            to.setRotation(0, 0);
            player.teleport(to, io.papermc.paper.entity.TeleportFlag.Relative.YAW, io.papermc.paper.entity.TeleportFlag.Relative.PITCH);
            return;
        }
        String command = String.format(java.util.Locale.ROOT, "minecraft:execute in %s run minecraft:tp %s %.4f %.4f %.4f",
            at.getWorld().getKey(), player.getName(), at.getX(), at.getY(), at.getZ());
        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) {
            throw new IllegalStateException("tp 指令沒有執行");
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onRedstone(BlockRedstoneEvent event) {
        int site = Ctx.siteOf(event.getBlock().getLocation());
        if (site < 0 || site >= SITES) {
            return;
        }
        Runnable body = pulses.get(site).poll();
        if (body != null) {
            body.run();
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        Consumer<PlayerMoveEvent> body = moves.remove(event.getPlayer().getName());
        if (body != null) {
            body.accept(event);
        }
    }

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        lifecycle.add("server-load " + event.getType() + " primary=" + Bukkit.isPrimaryThread());
        loaded.complete(event.getType());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        joinStates.merge("primary=" + Bukkit.isPrimaryThread() + " lookup=" + (Bukkit.getPlayerExact(player.getName()) == player)
            + " online=" + player.isOnline() + " valid=" + player.isValid(), 1, Integer::sum);
        joins.incrementAndGet();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        quitStates.merge("primary=" + Bukkit.isPrimaryThread() + " lookup=" + (Bukkit.getPlayerExact(player.getName()) == player)
            + " online=" + player.isOnline() + " valid=" + player.isValid() + " slots=" + player.getInventory().getSize(), 1, Integer::sum);
        quits.incrementAndGet();
    }

    int joins() {
        return joins.get();
    }

    Map<String, Integer> joinStates() {
        return joinStates;
    }

    HelperPlugin helper() {
        return (HelperPlugin) Bukkit.getPluginManager().getPlugin("CompatHelper");
    }

    // ---- 指令 ----

    void hook(String command, Hook body) {
        hooks.put(command, body);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("compatmark")) {
            Ctx t = new Ctx(this, "cmd.console-stdin", 0, 1000);
            t.put("args", List.of(args));
            t.put("primary", Bukkit.isPrimaryThread());
            t.put("console", sender instanceof org.bukkit.command.ConsoleCommandSender);
            mark = t;
            return true;
        }
        Hook hook = hooks.get(command.getName());
        if (hook == null) {
            return true;
        }
        try {
            return hook.run(sender, label, args);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equals("compatecho")) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (String word : List.of("alpha", "alpine", "beta")) {
            if (word.startsWith(args[args.length - 1])) {
                out.add(word + args.length);
            }
        }
        return out;
    }

}
