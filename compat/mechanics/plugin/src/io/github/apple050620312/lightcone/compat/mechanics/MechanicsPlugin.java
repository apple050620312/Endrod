package io.github.apple050620312.lightcone.compat.mechanics;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.NotePlayEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 等模擬玩家到齊後，把所有情境分散在世界各處同時執行，結果寫到資料夾的 out。 */
public final class MechanicsPlugin extends JavaPlugin implements Listener {

    /** 地塊每四個一群，群內相距 16 個區塊；群與群相距 128 個區塊，屬於不同區域。 */
    private static final int NEIGHBOR = 256;
    private static final int SPACING = 2048;
    private static final int COLUMNS = 6;

    /** 成對地塊的距離，112 個區塊。平常分屬兩個區域，中間站了玩家才會連在一起。 */
    private static final int PAIR_DISTANCE = 1792;
    private static final int PAIRS = 4;
    private static final int BRIDGES = 3;
    private static final int LONG_TICKS = 2200;
    private static final int SHORT_TICKS = 1200;

    private record Station(Stage stage, GameMode mode, double x, double y, double z, boolean near) {}

    /** 兩個地塊與中間的模擬玩家。 */
    private static final class Pair {
        int index;
        int x;
        int z;
        final List<Player> bridges = new ArrayList<>();
        final List<Stage> stages = new ArrayList<>();
        final AtomicInteger[] merges = {new AtomicInteger(), new AtomicInteger()};
        final AtomicInteger[] splits = {new AtomicInteger(), new AtomicInteger()};
    }

    private final Map<String, String> sabotage = new HashMap<>();
    private final List<Stage> stages = new ArrayList<>();
    private final List<Station> stations = new ArrayList<>();
    private final List<Pair> pairs = new ArrayList<>();
    private final Set<String> done = ConcurrentHashMap.newKeySet();
    private final Map<Stage, SpawnCounter> spawnCounters = new ConcurrentHashMap<>();
    private final Map<UUID, String> arrived = new ConcurrentHashMap<>();
    private NamespacedKey origin;
    private Path out;
    private boolean started;
    private boolean reported;
    private boolean regionized;
    private int cycle;
    private int near;
    private long globalTick;
    private int bots;

    private record SpawnCounter(CreatureSpawnEvent.SpawnReason reason, boolean cancel, AtomicInteger count) {}

    @Override
    public void onEnable() {
        origin = new NamespacedKey(this, "origin");
        out = getDataFolder().toPath().resolve("out");
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            regionized = true;
        } catch (ClassNotFoundException _) {
            regionized = false;
        }
        for (String entry : getConfig().getStringList("sabotage")) {
            String[] parts = entry.split("=", 2);
            sabotage.put(parts[0], parts[1]);
        }
        cycle = getConfig().getInt("cycle-ticks", 480);
        near = getConfig().getInt("near-ticks", 60);
        prepare(Bukkit.getWorlds().getFirst(), getConfig().getStringList("only"));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, _ -> globalTick(), 1, 1);
        getSLF4JLogger().info("{} 個情境，需要 {} 名模擬玩家", stages.size(), bots);
    }

    String sabotage(String name) {
        return sabotage.get(name);
    }

    // ---------------------------------------------------------------- 安排位置

    private void prepare(World world, List<String> only) {
        int cell = 0;
        for (Scene scene : Scenes.all()) {
            boolean single = scene.name().equals("natural_spawn") || scene.name().equals("spawner") || scene.name().equals("drops");
            if (scene.name().equals("natural_spawn")) {
                cell = (cell + 3) / 4 * 4;
            }
            for (String variant : single ? new String[] {"in"} : new String[] {"in", "edge"}) {
                int x = cellX(cell);
                int z = cellZ(cell);
                cell++;
                int shift = variant.equals("in") ? 2 : -6;
                add(only, new Stage(this, scene, scene.name() + '.' + variant, world, x, z, x + shift, z + shift, scene.ticks(), 2));
            }
        }
        cell = (cell + 3) / 4 * 4;
        for (Scene scene : Scenes.loadEdge()) {
            int x = cellX(cell);
            int z = cellZ(cell);
            cell++;
            add(only, new Stage(this, scene, scene.name(), world, x, z, x + 2, z + 2, scene.ticks(), 0));
        }
        for (int p = 0; p < PAIRS; p++) {
            Pair pair = new Pair();
            pair.index = p;
            pair.x = SPACING;
            pair.z = -8192 * (p + 1);
            // 有負載的地塊 tick 比較慢，記錄短一點才能在時間內跑完
            int ticks = p % 2 == 0 ? LONG_TICKS : SHORT_TICKS;
            for (int side = 0; side < 2; side++) {
                site(world, only, pair, side, ticks);
            }
            if (!pair.stages.isEmpty()) {
                pairs.add(pair);
                bots += 2 + BRIDGES;
            }
        }
    }

    private static int cellX(int cell) {
        return SPACING * (1 + cell / 4 % COLUMNS) + cell % 2 * NEIGHBOR;
    }

    private static int cellZ(int cell) {
        return SPACING * (1 + cell / 4 / COLUMNS) + cell / 2 % 2 * NEIGHBOR;
    }

    private void add(List<String> only, Stage stage) {
        if (!only.isEmpty() && only.stream().noneMatch(stage.name::startsWith)) {
            return;
        }
        stages.add(stage);
        if (stage.scene.bot()) {
            bots++;
            stations.add(switch (stage.scene.name()) {
                case "pearl" -> new Station(stage, GameMode.CREATIVE, stage.ox + 1.5, Stage.FLOOR, stage.oz + 5.5, true);
                case "spawner" -> new Station(stage, GameMode.CREATIVE, stage.ox + 6.5, Stage.FLOOR + 10, stage.oz + 6.5, true);
                case "natural_spawn" -> new Station(stage, GameMode.CREATIVE, stage.centerX, Stage.FLOOR + 30, stage.centerZ, false);
                default -> new Station(stage, GameMode.SPECTATOR, stage.ox + 6.5, Stage.FLOOR + 8, stage.oz + 6.5, true);
            });
        }
    }

    /** 第一個地塊的機關都在單一區塊內，第二個地塊的機關都跨在區塊邊界上。 */
    private void site(World world, List<String> only, Pair pair, int side, int ticks) {
        int x = pair.x + side * PAIR_DISTANCE;
        int shift = side == 0 ? 2 : 10;
        int i = 0;
        for (Scene scene : RegionScenes.all(ticks)) {
            int ox = x - 32 + i % 4 * 16 + shift;
            int oz = pair.z - 32 + i / 4 * 16 + shift;
            i++;
            Stage stage = new Stage(this, scene, "region." + scene.name() + '.' + pair.index + (side == 0 ? 'a' : 'b'), world, x, pair.z, ox, oz, ticks, 3);
            if (!only.isEmpty() && only.stream().noneMatch(stage.name::startsWith)) {
                continue;
            }
            stages.add(stage);
            pair.stages.add(stage);
            if (scene.name().equals("clock")) {
                stage.everyTick = () -> eachRegionTick(pair, side, stage);
            }
        }
    }

    /** 數分合次數，並讓部分地塊變慢。 */
    private void eachRegionTick(Pair pair, int side, Stage stage) {
        int otherX = pair.x + (1 - side) * PAIR_DISTANCE;
        boolean together = Bukkit.isOwnedByCurrentRegion(stage.world, otherX >> 4, pair.z >> 4);
        if (stage.scratch[0] != 0 && together != (stage.scratch[0] == 1)) {
            (together ? pair.merges : pair.splits)[side].incrementAndGet();
            stage.notes.add("第 " + stage.t + " 個 tick " + (together ? "合併" : "分割"));
        }
        stage.scratch[0] = together ? 1 : 2;
        stage.scratch[1] += together ? 1 : 0;
        if (stage.t == stage.ticks) {
            stage.notes.add("分合 合併=" + pair.merges[side] + " 分割=" + pair.splits[side] + " 同區tick=" + stage.scratch[1]);
        }
        // 單一執行緒的伺服器沒有「兩邊 TPS 不同」的情況，不需要變慢
        if (regionized && ((pair.index == 1 && side == 0) || (pair.index == 3 && side == 1 && stage.t % 400 < 200))) {
            try {
                Thread.sleep(pair.index == 1 ? 75 : 100);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---------------------------------------------------------------- 流程

    private void globalTick() {
        if (!started) {
            List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (players.size() < bots) {
                return;
            }
            started = true;
            players.sort(Comparator.comparing(Player::getName));
            begin(players);
        }
        globalTick++;
        for (Pair pair : pairs) {
            // 各組錯開，合併與分割才會發生在不同的時機
            long phase = (globalTick + pair.index * 120L) % cycle;
            if (phase == 0 || phase == near) {
                for (int i = 0; i < BRIDGES; i++) {
                    int x = pair.x + PAIR_DISTANCE / (BRIDGES + 1) * (i + 1);
                    World world = stages.getFirst().world;
                    teleport(pair.bridges.get(i), phase == 0 ? new Location(world, x + 0.5, Stage.FLOOR + 10, pair.z + 0.5) : parking(world));
                }
            }
        }
        if (!reported && done.size() == stages.size()) {
            reported = true;
            Stage.write(out.resolve("done.txt"), String.join("\n", new java.util.TreeSet<>(done)) + "\n");
            getSLF4JLogger().info("全部情境結束");
        }
    }

    private void begin(List<Player> players) {
        for (World world : Bukkit.getWorlds()) {
            world.setGameRule(GameRules.ADVANCE_TIME, false);
            world.setGameRule(GameRules.ADVANCE_WEATHER, false);
            world.setGameRule(GameRules.RANDOM_TICK_SPEED, 20);
            world.setGameRule(GameRules.SPAWN_WANDERING_TRADERS, false);
            world.setGameRule(GameRules.SPAWN_PATROLS, false);
            world.setGameRule(GameRules.SPAWN_PHANTOMS, false);
        }
        World main = Bukkit.getWorlds().getFirst();
        main.setTime(6000);
        main.setStorm(false);
        int next = 0;
        for (Station station : stations) {
            Player player = players.get(next++);
            station.stage.player = player;
            setup(player, station.mode, station.near ? 2 : 0, new Location(main, station.x, station.y, station.z, -90, 0));
        }
        for (Pair pair : pairs) {
            for (int side = 0; side < 2; side++) {
                setup(players.get(next++), GameMode.SPECTATOR, 2, new Location(main, pair.x + side * PAIR_DISTANCE + 0.5, Stage.FLOOR + 10, pair.z + 0.5));
            }
            for (int i = 0; i < BRIDGES; i++) {
                Player player = players.get(next++);
                pair.bridges.add(player);
                setup(player, GameMode.SPECTATOR, 0, parking(main));
            }
        }
        stages.forEach(Stage::start);
    }

    /** 沒有輪到的模擬玩家集中在同一處，離所有機關都很遠。 */
    private static Location parking(World world) {
        return new Location(world, -8191.5, Stage.FLOOR + 10, -8191.5);
    }

    private void setup(Player player, GameMode mode, int distance, Location to) {
        player.getScheduler().run(this, _ -> {
            player.setGameMode(mode);
            if (distance > 0) {
                player.setSimulationDistance(distance);
                player.setViewDistance(distance);
            }
            player.teleportAsync(to).thenAccept(ok -> {
                if (!ok) {
                    getSLF4JLogger().warn("{} 傳送失敗", player.getName());
                }
            });
        }, null);
    }

    private void teleport(Player player, Location to) {
        player.getScheduler().run(this, _ -> player.teleportAsync(to), null);
    }

    void finished(Stage stage, String text) {
        Stage.write(out.resolve(stage.name + ".log"), text);
        done.add(stage.name);
    }

    // ---------------------------------------------------------------- 事件

    private Stage stageAt(Location location) {
        for (Stage stage : stages) {
            if (stage.world == location.getWorld() && stage.scene.kind() != Kind.REGION
                && Math.abs(location.getX() - stage.centerX) < 64 && Math.abs(location.getZ() - stage.centerZ) < 64) {
                return stage;
            }
        }
        return null;
    }

    @EventHandler
    public void onNote(NotePlayEvent event) {
        Stage stage = stageAt(event.getBlock().getLocation());
        if (stage != null) {
            stage.record("note", stage.t + ":" + event.getInstrument() + ":" + event.getNote().getId());
        }
    }

    void countSpawns(Stage stage, CreatureSpawnEvent.SpawnReason reason, boolean cancel) {
        spawnCounters.put(stage, new SpawnCounter(reason, cancel, new AtomicInteger()));
    }

    int spawns(Stage stage) {
        return spawnCounters.get(stage).count.get();
    }

    @EventHandler
    public void onSpawn(CreatureSpawnEvent event) {
        CreatureSpawnEvent.SpawnReason reason = event.getSpawnReason();
        if (reason == CreatureSpawnEvent.SpawnReason.BUILD_IRONGOLEM || reason == CreatureSpawnEvent.SpawnReason.BUILD_SNOWMAN) {
            // 只比對有沒有做出來，不比對帶有亂數的走動
            event.getEntity().setAI(false);
            return;
        }
        Stage stage = stageAt(event.getLocation());
        if (reason == CreatureSpawnEvent.SpawnReason.NATURAL && (stage == null || !stage.scene.name().equals("natural_spawn"))) {
            // 自然生成的生物會走進別的機關
            event.setCancelled(true);
            return;
        }
        if (!(event.getEntity() instanceof Monster)) {
            return;
        }
        SpawnCounter counter = stage == null ? null : spawnCounters.get(stage);
        if (counter != null && counter.reason == event.getSpawnReason() && event.getLocation().getY() > Stage.FLOOR - 1) {
            counter.count.incrementAndGet();
            event.setCancelled(counter.cancel);
        }
    }

    /** 記下實體從哪裡出發，抵達其他世界時認得出來。 */
    void track(Entity entity, Stage stage, String label) {
        entity.getPersistentDataContainer().set(origin, PersistentDataType.STRING, stage.name + '|' + label);
    }

    @EventHandler
    public void onAdd(EntityAddToWorldEvent event) {
        Entity entity = event.getEntity();
        String from = entity.getPersistentDataContainer().get(origin, PersistentDataType.STRING);
        if (from != null && entity.getWorld() != Bukkit.getWorlds().getFirst() && entity instanceof Item item) {
            String old = arrived.put(entity.getUniqueId(), from + '|' + Stage.text(item.getItemStack()) + '|' + entity.getWorld().getEnvironment());
            if (old != null) {
                getSLF4JLogger().info("同一個物品再次出現：{}", old);
            }
        }
    }

    boolean hasArrived(Entity entity) {
        return arrived.containsKey(entity.getUniqueId());
    }

    String arrivals(Stage stage) {
        Map<String, Integer> counts = new TreeMap<>();
        for (String text : arrived.values()) {
            if (text.startsWith(stage.name + '|')) {
                counts.merge(text.substring(stage.name.length() + 1), 1, Integer::sum);
            }
        }
        return counts.toString().replace(" ", "");
    }
}
