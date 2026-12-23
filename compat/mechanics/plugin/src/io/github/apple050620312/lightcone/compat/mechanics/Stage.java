package io.github.apple050620312.lightcone.compat.mechanics;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * 一座機關的執行環境：座標換算、排定動作、逐 tick 記錄。
 *
 * <p>所有方法都由擁有機關位置的執行緒呼叫。每個 tick 先記錄再執行當下的動作，所以第 t 筆是動作之前的狀態。
 */
final class Stage {

    static final int FLOOR = 100;
    private static final int CLEAR = 24;
    private static final int CLEAR_HEIGHT = 27;
    /** 許多實體的行為依「年齡加編號」輪流執行，所以只使用編號是這個數倍數的實體。 */
    private static final int ID_STEP = 40;

    final MechanicsPlugin plugin;
    final Scene scene;
    final String name;
    final World world;
    /** 所在地塊的中心，是 256 的倍數，同時是區塊與區塊群組的邊界。 */
    final int centerX;
    final int centerZ;
    final int ox;
    final int oz;
    final int ticks;
    /** 載入中心四周幾圈區塊；0 代表只有原點所在的區塊。 */
    private final int ticketRadius;
    volatile Player player;

    int t = -1;
    private int waited;
    private volatile ScheduledTask task;
    private final TreeMap<Integer, List<Runnable>> script = new TreeMap<>();
    private final List<Runnable> samplers = new ArrayList<>();
    private final StringBuilder log = new StringBuilder();
    private final Map<String, String> last = new HashMap<>();
    private final Map<String, Integer> changes = new HashMap<>();
    private final Map<String, Integer> expected = new LinkedHashMap<>();
    private final List<String> failures = new ArrayList<>();
    private final List<Inventory> inventories = new ArrayList<>();
    private final Set<Block> placed = new LinkedHashSet<>();
    private Entity firstEntity;
    private int decimals = -1;
    private final String sabotage;
    private long startedAt;
    /** 區域測試用：每個 tick 呼叫一次。 */
    Runnable everyTick = () -> {};
    final List<String> notes = new ArrayList<>();
    /** 給情境存放少量狀態。 */
    final int[] scratch = new int[4];

    Stage(MechanicsPlugin plugin, Scene scene, String name, World world, int centerX, int centerZ, int ox, int oz, int ticks, int ticketRadius) {
        this.plugin = plugin;
        this.scene = scene;
        this.name = name;
        this.world = world;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.ox = ox;
        this.oz = oz;
        this.ticks = ticks;
        this.ticketRadius = ticketRadius;
        this.sabotage = plugin.sabotage(name);
    }

    // ---------------------------------------------------------------- 執行

    /** 由全域執行緒呼叫。 */
    void start() {
        // 先非同步載入。直接加票券會讓單一執行緒的伺服器當場停下來產生地形
        forTicketChunks((x, z) -> world.getChunkAtAsync(x, z).thenAccept(_ -> world.addPluginChunkTicket(x, z, plugin)));
        task = Bukkit.getRegionScheduler().runAtFixedRate(plugin, world, ox >> 4, oz >> 4, _ -> guarded(), 1, 1);
    }

    private void guarded() {
        try {
            tick();
        } catch (Throwable e) {
            plugin.getSLF4JLogger().error("情境 {} 在第 {} 個 tick 失敗", name, t, e);
            fail("例外 " + e);
            finish();
        }
    }

    private void tick() {
        if (t < 0 && !ready()) {
            return;
        }
        if ("skip".equals(sabotage) && t == ticks / 2) {
            sabotageUsed();
            t++;
        }
        t++;
        if (t == 0) {
            startedAt = System.nanoTime();
            scene.build().accept(this);
        }
        for (Runnable sampler : samplers) {
            sampler.run();
        }
        everyTick.run();
        if (t >= ticks) {
            if (!"stop".equals(sabotage)) {
                finish();
            }
            return;
        }
        sabotageNow();
        List<Runnable> actions = script.remove(t);
        if (actions != null) {
            actions.forEach(Runnable::run);
        }
    }

    /** 區塊都開始執行、玩家也到齊後清空場地，再等光照穩定。 */
    private boolean ready() {
        if (waited == 0) {
            boolean[] loaded = {true};
            forTicketChunks((x, z) -> loaded[0] &= world.isChunkLoaded(x, z) && Bukkit.isOwnedByCurrentRegion(world, x, z)
                && world.getChunkAt(x, z).getLoadLevel() == Chunk.LoadLevel.ENTITY_TICKING);
            if (ticketRadius == 0) {
                // 執行中的區塊外面還有兩圈已載入的區塊
                for (int x = -2; x <= 2; x++) {
                    for (int z = -2; z <= 2; z++) {
                        loaded[0] &= world.isChunkLoaded((ox >> 4) + x, (oz >> 4) + z);
                    }
                }
            }
            if (!loaded[0] || (scene.bot() && !playerHere())) {
                return false;
            }
            if (ticketRadius > 0) {
                clear(true);
            }
        }
        return ++waited > 40;
    }

    private boolean playerHere() {
        Player p = player;
        return p != null && Bukkit.isOwnedByCurrentRegion(p) && p.getWorld() == world
            && Math.abs(p.getX() - centerX) < 64 && Math.abs(p.getZ() - centerZ) < 64;
    }

    private void finish() {
        task.cancel();
        expected.forEach((prefix, min) -> {
            int count = changes.entrySet().stream().filter(e -> e.getKey().startsWith(prefix)).mapToInt(Map.Entry::getValue).sum();
            if (count < min) {
                fail("機關沒有動作：" + prefix + " 只變化 " + count + " 次，至少要 " + min + " 次");
            }
        });
        if (sabotage != null && !sabotageDone) {
            fail("指定的破壞方式沒有生效：" + sabotage);
        }
        double seconds = (System.nanoTime() - startedAt) / 1e9;
        StringBuilder out = new StringBuilder("# scene " + scene.name() + " " + scene.kind() + "\n").append(log);
        notes.forEach(n -> out.append("# note ").append(n).append('\n'));
        out.append("# note 每 tick 平均毫秒 ").append(String.format(Locale.ROOT, "%.1f", seconds * 1000 / Math.max(1, t))).append('\n');
        failures.forEach(f -> out.append("# fail ").append(f).append('\n'));
        out.append("# end ").append(t).append('\n');
        if (ticketRadius > 0) {
            clear(false);
        } else {
            for (Entity e : world.getNearbyEntities(at(6, 0, 6), 40, 60, 40, e -> !(e instanceof Player))) {
                e.remove();
            }
            placed.forEach(b -> b.setType(Material.AIR, false));
        }
        forTicketChunks((x, z) -> world.removePluginChunkTicket(x, z, plugin));
        plugin.finished(this, out.toString());
    }

    static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private interface ChunkAction {
        void run(int x, int z);
    }

    private void forTicketChunks(ChunkAction action) {
        if (ticketRadius == 0) {
            action.run(ox >> 4, oz >> 4);
            return;
        }
        for (int x = -ticketRadius; x < ticketRadius; x++) {
            for (int z = -ticketRadius; z < ticketRadius; z++) {
                action.run((centerX >> 4) + x, (centerZ >> 4) + z);
            }
        }
    }

    private void clear(boolean floor) {
        // 區域測試的多座機關共用一個地塊，各自只清理自己的 16×16 範圍
        boolean shared = scene.kind() == Kind.REGION;
        int minX = shared ? ox - 2 : centerX - CLEAR;
        int minZ = shared ? oz - 2 : centerZ - CLEAR;
        int size = shared ? 16 : 2 * CLEAR;
        for (Entity e : world.getNearbyEntities(new BoundingBox(minX, FLOOR - 4, minZ, minX + size, FLOOR + 60, minZ + size), e -> !(e instanceof Player))) {
            e.remove();
        }
        BlockData air = Material.AIR.createBlockData();
        BlockData base = Material.OBSIDIAN.createBlockData();
        for (int x = minX; x < minX + size; x++) {
            for (int z = minZ; z < minZ + size; z++) {
                for (int y = FLOOR - 3; y < FLOOR + CLEAR_HEIGHT; y++) {
                    Block block = world.getBlockAt(x, y, z);
                    BlockData want = y < FLOOR && floor ? base : air;
                    if (block.getType() != want.getMaterial()) {
                        block.setBlockData(want, false);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 刻意弄壞，用來確認比對抓得到

    private boolean sabotageDone;

    private void sabotageUsed() {
        sabotageDone = true;
    }

    private void sabotageNow() {
        if (sabotage == null) {
            return;
        }
        switch (sabotage) {
            case "late" -> {
                // 之後的動作全部晚一個 tick
                if (t == 1) {
                    TreeMap<Integer, List<Runnable>> moved = new TreeMap<>();
                    script.forEach((k, v) -> moved.put(k + 1, v));
                    script.clear();
                    script.putAll(moved);
                    sabotageUsed();
                }
            }
            case "idle" -> {
                script.clear();
                sabotageUsed();
            }
            case "dup", "lose" -> {
                if (t >= 30 && !sabotageDone) {
                    for (Inventory inventory : inventories) {
                        for (int slot = 0; slot < inventory.getSize(); slot++) {
                            ItemStack item = inventory.getItem(slot);
                            if (item != null && item.getAmount() > 1) {
                                item.setAmount(item.getAmount() + (sabotage.equals("dup") ? 1 : -1));
                                inventory.setItem(slot, item);
                                sabotageUsed();
                                return;
                            }
                        }
                    }
                }
            }
            case "nudge" -> {
                if (t >= 3 && !sabotageDone && firstEntity != null && firstEntity.isValid()) {
                    firstEntity.setVelocity(firstEntity.getVelocity().add(new Vector(1e-6, 0, 0)));
                    sabotageUsed();
                }
            }
            case "stop", "skip" -> sabotageUsed();
            default -> throw new IllegalArgumentException("不認得的破壞方式 " + sabotage);
        }
        if (sabotage.equals("skip") && t < ticks / 2) {
            sabotageDone = false;
        }
    }

    // ---------------------------------------------------------------- 佈置

    Block block(int x, int y, int z) {
        return world.getBlockAt(ox + x, FLOOR + y, oz + z);
    }

    Location at(double x, double y, double z) {
        return new Location(world, ox + x, FLOOR + y, oz + z);
    }

    /** 放置方塊，不觸發鄰居更新。 */
    void set(int x, int y, int z, String data) {
        placed.add(block(x, y, z));
        block(x, y, z).setBlockData(Bukkit.createBlockData(data), false);
    }

    /** 放置方塊並觸發鄰居更新。 */
    void put(int x, int y, int z, String data) {
        placed.add(block(x, y, z));
        block(x, y, z).setBlockData(Bukkit.createBlockData(data), true);
    }

    void fill(int x1, int y1, int z1, int x2, int y2, int z2, String data) {
        BlockData parsed = Bukkit.createBlockData(data);
        for (int x = x1; x <= x2; x++) {
            for (int y = y1; y <= y2; y++) {
                for (int z = z1; z <= z2; z++) {
                    placed.add(block(x, y, z));
                    block(x, y, z).setBlockData(parsed, false);
                }
            }
        }
    }

    /** 紅石線。sides 是連接的方向，例如 "ew"。 */
    void wire(int x, int y, int z, String sides) {
        StringBuilder data = new StringBuilder("redstone_wire[power=0");
        for (String side : List.of("north", "east", "south", "west")) {
            data.append(',').append(side).append('=').append(sides.indexOf(side.charAt(0)) >= 0 ? "side" : "none");
        }
        set(x, y, z, data.append(']').toString());
    }

    Inventory inventory(int x, int y, int z) {
        return ((InventoryHolder) block(x, y, z).getState(false)).getInventory();
    }

    void item(int x, int y, int z, int slot, Material material, int amount) {
        inventory(x, y, z).setItem(slot, new ItemStack(material, amount));
    }

    <T extends Entity> T spawn(Class<T> type, double x, double y, double z, Consumer<T> setup) {
        for (int i = 0; i < 100_000; i++) {
            T entity = world.createEntity(at(x, y, z), type);
            if (entity.getEntityId() % ID_STEP == 0) {
                entity.setVelocity(new Vector());
                entity.setPersistent(true);
                setup.accept(entity);
                world.addEntity(entity);
                if (firstEntity == null) {
                    firstEntity = entity;
                }
                return entity;
            }
        }
        throw new IllegalStateException("取不到合適的實體編號");
    }

    Item drop(double x, double y, double z, Material material, int amount) {
        return spawn(Item.class, x, y, z, item -> item.setItemStack(new ItemStack(material, amount)));
    }

    // ---------------------------------------------------------------- 動作

    void at(int tick, Runnable action) {
        script.computeIfAbsent(tick, _ -> new ArrayList<>()).add(action);
    }

    void every(int first, int period, Runnable action) {
        for (int i = first; i < ticks; i += period) {
            at(i, action);
        }
    }

    /** 在 from 放紅石磚，在 to 拿掉。 */
    void pulse(int x, int y, int z, int from, int to) {
        at(from, () -> put(x, y, z, "redstone_block"));
        at(to, () -> put(x, y, z, "air"));
    }

    // ---------------------------------------------------------------- 記錄

    /** 只在內容改變時寫入一行。 */
    void record(String key, String value) {
        if (value.equals(last.put(key, value))) {
            return;
        }
        log.append(t).append(' ').append(key).append(' ').append(value).append('\n');
        if (t > 0) {
            changes.merge(key, 1, Integer::sum);
        }
    }

    /** 不比對發生的時間，只比對最後的值。 */
    void result(String key, Object value) {
        log.append("= ").append(key).append(' ').append(value).append('\n');
    }

    void fail(String reason) {
        if (failures.size() < 20) {
            failures.add("第 " + t + " 個 tick：" + reason);
        }
    }

    /** 這個開頭的內容至少要變化幾次，避免機關沒動卻算通過。 */
    void expect(String prefix, int min) {
        expected.put(prefix, min);
    }

    void sample(Runnable sampler) {
        samplers.add(sampler);
    }

    void watch(String key, Supplier<Object> value) {
        samplers.add(() -> record(key, String.valueOf(value.get())));
    }

    void watchBlock(String key, int x, int y, int z) {
        watch(key, () -> text(block(x, y, z).getBlockData()));
    }

    /** 記錄範圍內每個方塊的變化。 */
    void watchBox(String key, int x1, int y1, int z1, int x2, int y2, int z2) {
        List<Block> blocks = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int y = y1; y <= y2; y++) {
            for (int x = x1; x <= x2; x++) {
                for (int z = z1; z <= z2; z++) {
                    blocks.add(block(x, y, z));
                    keys.add(key + '[' + x + ',' + y + ',' + z + ']');
                }
            }
        }
        BlockData[] seen = new BlockData[blocks.size()];
        samplers.add(() -> {
            for (int i = 0; i < seen.length; i++) {
                BlockData now = blocks.get(i).getBlockData();
                if (!now.equals(seen[i])) {
                    // 第 0 個 tick 不列出空氣，避免紀錄太長
                    if (seen[i] != null || !now.getMaterial().isAir()) {
                        record(keys.get(i), text(now));
                    }
                    seen[i] = now;
                }
            }
        });
    }

    void watchInventory(String key, int x, int y, int z) {
        watchInventory(key, inventory(x, y, z));
    }

    void watchInventory(String key, Inventory inventory) {
        inventories.add(inventory);
        watch(key, () -> text(inventory));
    }

    /** 固定小數位數。區域測試的同一座機關蓋在不同座標，浮點數尾數會不同。 */
    void round(int decimals) {
        this.decimals = decimals;
    }

    /** 記錄附近的實體。依出現順序編號，所以和伺服器的實體編號無關。 */
    void watchEntities(String key, double radius, Predicate<Entity> filter) {
        Map<UUID, String> names = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        BoundingBox box = BoundingBox.of(at(6, 0, 6), radius, 60, radius);
        samplers.add(() -> {
            List<Entity> found = new ArrayList<>(world.getNearbyEntities(box, e -> !(e instanceof Player) && filter.test(e)));
            found.sort(Comparator.comparingInt(Entity::getEntityId));
            Map<UUID, Entity> present = new HashMap<>();
            for (Entity e : found) {
                present.put(e.getUniqueId(), e);
                String label = names.computeIfAbsent(e.getUniqueId(), _ -> {
                    String type = e.getType().getKey().getKey();
                    return key + '.' + type + '#' + counts.merge(type, 1, Integer::sum);
                });
                record(label, text(e));
            }
            names.forEach((id, label) -> {
                if (!present.containsKey(id)) {
                    record(label, "gone");
                }
            });
        });
    }

    /** 總數從第 0 個 tick 開始就不可以改變。 */
    void conserve(String key, Supplier<Integer> count) {
        int[] first = {-1};
        samplers.add(() -> {
            int now = count.get();
            if (first[0] < 0) {
                first[0] = now;
                if (now == 0) {
                    fail(key + " 的總數一開始就是 0");
                }
            } else if (now != first[0]) {
                fail(key + " 的總數從 " + first[0] + " 變成 " + now);
                first[0] = now;
            }
            record(key, String.valueOf(now));
        });
    }

    /** 已登記的容器與掉落物內的物品總數。 */
    int totalItems() {
        int sum = 0;
        for (Inventory inventory : inventories) {
            for (ItemStack item : inventory.getContents()) {
                sum += item == null ? 0 : item.getAmount();
            }
        }
        for (Entity e : world.getNearbyEntities(at(6, 0, 6), 16, 20, 16, e -> e instanceof Item)) {
            sum += ((Item) e).getItemStack().getAmount();
        }
        return sum;
    }

    // ---------------------------------------------------------------- 文字格式

    static String text(BlockData data) {
        return data.getAsString().replace("minecraft:", "").replace(' ', '_');
    }

    static String text(ItemStack item) {
        String name = item.getType().getKey().getKey();
        if (item.getItemMeta() instanceof PotionMeta potion && potion.getBasePotionType() != null) {
            name += ":" + potion.getBasePotionType().name().toLowerCase(Locale.ROOT);
        }
        return name + "*" + item.getAmount();
    }

    static String text(Inventory inventory) {
        StringBuilder text = new StringBuilder("{");
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack item = inventory.getItem(i);
            if (item != null && !item.isEmpty()) {
                text.append(text.length() > 1 ? "," : "").append(i).append(':').append(text(item));
            }
        }
        return text.append('}').toString();
    }

    String text(double value) {
        if (decimals < 0) {
            return Double.toString(value);
        }
        double scale = Math.pow(10, decimals);
        return Double.toString(Math.round(value * scale) / scale + 0.0);
    }

    String text(Entity e) {
        Vector v = e.getVelocity();
        Location l = e.getLocation();
        String text = "pos=" + text(l.getX() - ox) + ',' + text(l.getY() - FLOOR) + ',' + text(l.getZ() - oz)
            + ";vel=" + text(v.getX()) + ',' + text(v.getY()) + ',' + text(v.getZ()) + ";ground=" + e.isOnGround();
        if (e instanceof Item item) {
            text += ";item=" + text(item.getItemStack());
        } else if (e instanceof TNTPrimed tnt) {
            text += ";fuse=" + tnt.getFuseTicks();
        } else if (e instanceof InventoryHolder holder) {
            text += ";inv=" + text(holder.getInventory());
        }
        return text;
    }
}
