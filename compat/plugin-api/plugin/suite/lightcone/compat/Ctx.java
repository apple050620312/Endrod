package lightcone.compat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.scheduler.BukkitTask;

/** 情境可以使用的工具，以及要輸出的值。 */
final class Ctx {
    @FunctionalInterface
    interface Action {
        void run() throws Exception;
    }

    private static final int SITE_GAP = 4000;

    final SuitePlugin plugin;
    final String id;
    /** 每個情境固定的編號，用來分配不重疊的地點。 */
    private final int number;
    private final long deadline;
    private final Map<String, Object> values = new LinkedHashMap<>();
    private final Map<String, Boolean> invariants = new LinkedHashMap<>();
    private final Map<String, Object> info = new LinkedHashMap<>();
    private final Deque<Action> cleanups = new ArrayDeque<>();
    private final List<Listener> listeners = Collections.synchronizedList(new ArrayList<>());

    Ctx(SuitePlugin plugin, String id, int number, long limitMs) {
        this.plugin = plugin;
        this.id = id;
        this.number = number;
        this.deadline = System.nanoTime() + limitMs * 1_000_000;
    }

    // ---- 輸出 ----

    /** 必須和標準答案完全相同的值。 */
    synchronized void put(String key, Object value) {
        if (values.put(key, normal(value)) != null) {
            throw new IllegalStateException("重複的欄位 " + key);
        }
    }

    /** 本來就不固定、只能檢查條件的項目。在 Paper 上也必須成立。 */
    synchronized void inv(String key, boolean holds) {
        invariants.merge(key, holds, Boolean::logicalAnd);
    }

    /** 只供人閱讀，不參與比對。 */
    synchronized void info(String key, Object value) {
        info.put(key, normal(value));
    }

    synchronized Map<String, Object> values() {
        return new LinkedHashMap<>(values);
    }

    synchronized Map<String, Boolean> invariants() {
        return new LinkedHashMap<>(invariants);
    }

    synchronized Map<String, Object> info() {
        return new LinkedHashMap<>(info);
    }

    static Object normal(Object value) {
        return switch (value) {
            case null -> "null";
            case Boolean b -> b;
            case Integer i -> i;
            case Long l -> l;
            case Number n -> String.format(Locale.ROOT, "%.3f", n.doubleValue());
            case Location l -> at(l);
            case Class<?> c -> c.getSimpleName();
            case Throwable e -> e.getClass().getSimpleName();
            case Iterable<?> list -> {
                List<Object> out = new ArrayList<>();
                synchronized (value) {
                    for (Object item : list) {
                        out.add(normal(item));
                    }
                }
                yield out;
            }
            default -> value.toString();
        };
    }

    static String at(Location l) {
        return l == null ? "null" : String.format(Locale.ROOT, "%s %.2f %.2f %.2f", l.getWorld() == null ? "null" : l.getWorld().getName(), l.getX(), l.getY(), l.getZ());
    }

    // ---- 執行位置 ----

    long remaining() throws TimeoutException {
        long left = deadline - System.nanoTime();
        if (left <= 0) {
            throw new TimeoutException("情境超過時間上限");
        }
        return left;
    }

    <T> T await(Future<T> future) throws Exception {
        try {
            return future.get(remaining(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    /** 在 runTask 的同步工作內執行。 */
    <T> T main(Callable<T> body) throws Exception {
        CompletableFuture<T> done = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(plugin, () -> complete(done, body));
        return await(done);
    }

    void run(Action body) throws Exception {
        main(() -> {
            body.run();
            return null;
        });
    }

    /** 在 runTaskAsynchronously 內執行。 */
    <T> T async(Callable<T> body) throws Exception {
        CompletableFuture<T> done = new CompletableFuture<>();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> complete(done, body));
        return await(done);
    }

    /** 至少等待指定的 tick 數。 */
    void ticks(int count) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Bukkit.getScheduler().runTaskLater(plugin, () -> done.complete(null), count);
        await(done);
    }

    /** 在指定地點自然發生的紅石事件內執行，觸發者是方塊 tick，不是外掛。 */
    <T> T inEvent(int site, Callable<T> body) throws Exception {
        CompletableFuture<T> done = new CompletableFuture<>();
        plugin.pulse(site, () -> complete(done, body));
        return await(done);
    }

    void runInEvent(int site, Action body) throws Exception {
        inEvent(site, () -> {
            body.run();
            return null;
        });
    }

    /** 在玩家自己送出封包引起的 PlayerMoveEvent 內執行。 */
    <T> T inMove(Player player, java.util.function.Function<PlayerMoveEvent, T> body) throws Exception {
        CompletableFuture<T> done = new CompletableFuture<>();
        plugin.onNextMove(player, event -> complete(done, () -> body.apply(event)));
        run(() -> plugin.nudge(player));
        return await(done);
    }

    static <T> void complete(CompletableFuture<T> done, Callable<T> body) {
        try {
            done.complete(body.call());
        } catch (Throwable e) {
            done.completeExceptionally(e instanceof Exception ? e : new RuntimeException(e));
        }
    }

    /** 等到條件成立；條件在同步工作內檢查。逾時回傳 false。 */
    boolean until(int maxTicks, Callable<Boolean> condition) throws Exception {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        AtomicReference<BukkitTask> task = new AtomicReference<>();
        int[] runs = {0};
        task.set(Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (done.isDone()) {
                return;
            }
            try {
                if (condition.call()) {
                    done.complete(true);
                } else if (++runs[0] >= maxTicks) {
                    done.complete(false);
                }
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        }, 1, 1));
        try {
            return await(done);
        } finally {
            task.get().cancel();
        }
    }

    /** 回傳例外的類別名稱；沒有例外時回傳 none。 */
    static String thrown(Action body) {
        try {
            body.run();
            return "none";
        } catch (Throwable e) {
            return e.getClass().getSimpleName();
        }
    }

    static int tick() {
        return Bukkit.getCurrentTick();
    }

    List<String> trace() {
        return Collections.synchronizedList(new ArrayList<>());
    }

    // ---- 監聽 ----

    <E extends Event> Listener on(Class<E> type, EventPriority priority, boolean ignoreCancelled, Consumer<E> body) {
        Listener listener = new Listener() {
        };
        Bukkit.getPluginManager().registerEvent(type, listener, priority, (ignored, event) -> {
            if (type.isInstance(event)) {
                body.accept(type.cast(event));
            }
        }, plugin, ignoreCancelled);
        listeners.add(listener);
        return listener;
    }

    <E extends Event> Listener on(Class<E> type, Consumer<E> body) {
        return on(type, EventPriority.NORMAL, false, body);
    }

    void track(Listener listener) {
        listeners.add(listener);
    }

    // ---- 地點 ----

    static int sites() {
        return SuitePlugin.SITES;
    }

    static World world() {
        return Bukkit.getWorlds().get(0);
    }

    /** 每個地點相隔四千格，遠大於任何會合併區域的距離。 */
    static Location site(int index) {
        return new Location(world(), (index % 4) * SITE_GAP + 8.5, SuitePlugin.GROUND + 1, (index / 4) * SITE_GAP + 8.5);
    }

    static int siteOf(Location l) {
        return Math.floorDiv(l.getBlockX() + SITE_GAP / 2, SITE_GAP) + 4 * Math.floorDiv(l.getBlockZ() + SITE_GAP / 2, SITE_GAP);
    }

    /** 這個情境在某個地點專用的 6×6 空地，已載入而且會 tick。 */
    Location spot(int site) {
        int slot = number % 144;
        int row = slot / 12;
        Location base = site(site);
        return base.add(-33 + slot % 12 * 6, 0, row < 6 ? 20 + row * 6 : -20 - (row - 6) * 6);
    }

    Block block(int site, int dx, int dy, int dz) {
        return spot(site).add(dx, dy, dz).getBlock();
    }

    /** 這個情境專用、從來沒有載入過的位置。 */
    Location remote(int index) {
        return new Location(world(), 100_008.5 + number * 1000, SuitePlugin.GROUND + 1, 50_008.5 + index * 1000);
    }

    /** 每個地點有兩位模擬玩家：0 固定留守，1 可以傳送。 */
    static Player bot(int site, int index) {
        Player player = Bukkit.getPlayerExact(String.format("b%04d", site + index * SuitePlugin.SITES));
        if (player == null) {
            throw new IllegalStateException("模擬玩家不在線上 " + site + "/" + index);
        }
        return player;
    }

    static List<Player> bots() {
        List<Player> out = new ArrayList<>();
        for (int index = 0; index < 2; index++) {
            for (int site = 0; site < sites(); site++) {
                out.add(bot(site, index));
            }
        }
        return out;
    }

    static Location home(int site, int index) {
        return site(site).add(index * 3, 0, 0);
    }

    /** 放一個沒有 AI、不會移動的動物並加上本情境的標籤。 */
    <T extends org.bukkit.entity.Mob> T still(Location at, Class<T> type) {
        T mob = at.getWorld().spawn(at, type);
        mob.setAI(false);
        mob.addScoreboardTag(tag());
        return mob;
    }

    String tag() {
        return "c" + number;
    }

    void cleanup(Action action) {
        synchronized (cleanups) {
            cleanups.push(action);
        }
    }

    /** 情境結束時把方塊改回空氣。 */
    Block temp(Block block, Material type) {
        block.setType(type);
        cleanup(() -> {
            if (block.getState() instanceof org.bukkit.block.Container box) {
                box.getInventory().clear();
            }
            block.setType(Material.AIR, false);
        });
        return block;
    }

    /** 在指定地點的空地放一個方塊，從測試執行緒呼叫。 */
    Block temp0(int site, Material type) throws Exception {
        return main(() -> temp(block(site, 1, 0, 1), type));
    }

    /** 移除附近所有不是玩家的實體。 */
    void sweep(Location at, double radius) {
        for (Entity entity : at.getWorld().getNearbyEntities(at, radius, radius, radius)) {
            if (!(entity instanceof Player)) {
                entity.remove();
            }
        }
    }

    void close() {
        synchronized (listeners) {
            listeners.forEach(HandlerList::unregisterAll);
        }
        List<Action> pending;
        synchronized (cleanups) {
            pending = new ArrayList<>(cleanups);
            cleanups.clear();
        }
        if (pending.isEmpty()) {
            return;
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                for (Action action : pending) {
                    try {
                        action.run();
                    } catch (Throwable e) {
                        info("cleanup_error", e.toString());
                    }
                }
                done.complete(null);
            });
            done.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            info("cleanup_error", e.toString());
        }
    }
}
