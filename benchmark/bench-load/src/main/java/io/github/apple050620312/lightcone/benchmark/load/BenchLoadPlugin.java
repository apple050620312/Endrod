package io.github.apple050620312.lightcone.benchmark.load;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * 玩家分散與集中的負載。指令：
 * <ul>
 *   <li>{@code bench-load build <塊數> <間距>}：產生地形並蓋好所有的地，只在製作世界時使用。</li>
 *   <li>{@code bench-load place <spread|town> <人數> <間距>}：在玩家加入之前送出，之後加入的玩家會被送到自己的位置。</li>
 * </ul>
 * 進度用和其他測試外掛相同的 {@code BENCH <JSON>} 格式回報。
 */
public final class BenchLoadPlugin extends JavaPlugin implements Listener {

    /** 每塊地要產生完整地形的半徑：視距 7，加上載入時需要的鄰居。 */
    private static final int RADIUS = 10;
    private static final int TOWN_RADIUS = 14;
    private static final int PARALLEL_PLOTS = 6;
    /** 玩家每隔幾個 tick 做一次動作。 */
    private static final int ACTION_TICKS = 100;

    private final AtomicInteger placed = new AtomicInteger();
    private volatile Plots plots;
    private volatile boolean town;
    private volatile int expected = -1;

    @Override
    public void onEnable() {
        this.getServer().getPluginManager().registerEvents(this, this);
        this.getServer().getGlobalRegionScheduler().run(this, task -> this.event("ready", ""));
    }

    private void event(final String name, final String fields) {
        this.getLogger().info("BENCH {\"src\":\"load\",\"event\":\"" + name + "\"" + fields + "}");
    }

    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) {
            return true;
        }
        switch (args.length == 0 ? "" : args[0]) {
            case "build" -> {
                this.plots = new Plots(Integer.parseInt(args[2]));
                this.build(Integer.parseInt(args[1]));
            }
            case "place" -> {
                this.plots = new Plots(Integer.parseInt(args[3]));
                this.town = args[1].equals("town");
                this.expected = Integer.parseInt(args[2]);
                this.event("placing", ",\"players\":" + this.expected);
            }
            default -> this.event("error", ",\"message\":\"unknown command\"");
        }
        return true;
    }

    // ---------------------------------------------------------------- 製作世界

    private void build(final int count) {
        final World world = this.getServer().getWorlds().getFirst();
        final Builder builder = new Builder(world);
        final AtomicInteger next = new AtomicInteger(-1);
        final AtomicInteger done = new AtomicInteger();
        for (int i = 0; i < PARALLEL_PLOTS; i++) {
            this.buildNext(world, builder, next, done, count);
        }
    }

    private void buildNext(final World world, final Builder builder, final AtomicInteger next, final AtomicInteger done,
                           final int count) {
        final int index = next.getAndIncrement();
        if (index >= count) {
            return;
        }
        // -1 是集中用的地方
        final Plots.Spot center = index < 0 ? this.plots.town() : this.plots.plot(index);
        final int radius = index < 0 ? TOWN_RADIUS : RADIUS;
        final List<CompletableFuture<Chunk>> chunks = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                chunks.add(world.getChunkAtAsync((center.x() >> 4) + dx, (center.z() >> 4) + dz, true));
            }
        }
        final Location at = new Location(world, center.x(), 100, center.z());
        CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new)).whenComplete((ignored, failure) ->
            this.getServer().getRegionScheduler().execute(this, at, () -> {
                try {
                    if (failure != null) {
                        throw new IllegalStateException(failure);
                    }
                    if (index < 0) {
                        builder.town(center);
                        // 重生點放在已經產生的地方，玩家加入時才不必當場產生地形
                        if (!world.setSpawnLocation(center.x(), builder.ground(center) + 1, center.z())) {
                            throw new IllegalStateException("不能設定重生點");
                        }
                    } else {
                        builder.plot(center);
                    }
                } catch (final RuntimeException e) {
                    this.getLogger().log(java.util.logging.Level.SEVERE, "布置失敗", e);
                    this.event("error", ",\"message\":\"build failed\"");
                    return;
                }
                if (done.incrementAndGet() == count + 1) {
                    this.event("built", ",\"plots\":" + count);
                } else {
                    this.buildNext(world, builder, next, done, count);
                }
            }));
    }

    // ---------------------------------------------------------------- 玩家

    /** 測試玩家的名稱是 b0000 格式；其他人回傳 -1。 */
    static int number(final String name) {
        return name.matches("b\\d{4}") ? Integer.parseInt(name.substring(1)) : -1;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(final PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        final int index = number(player.getName());
        if (index < 0 || index >= this.expected) {
            return;
        }
        final World world = this.getServer().getWorlds().getFirst();
        final Plots.Spot spot = this.town ? this.plots.townPlayer(index) : this.plots.spreadPlayer(index);
        final Location any = new Location(world, spot.x(), 100, spot.z());
        world.getChunkAtAsync(any).thenRun(() -> this.getServer().getRegionScheduler().execute(this, any, () -> {
            final int y = world.getHighestBlockYAt(spot.x(), spot.z(), HeightMap.MOTION_BLOCKING_NO_LEAVES);
            final Location to = new Location(world, spot.x() + 0.5, y + 1, spot.z() + 0.5);
            this.move(player, to, index, 0);
        }));
    }

    private void move(final Player player, final Location to, final int index, final int attempt) {
        player.getScheduler().runDelayed(this, task -> player.teleportAsync(to).thenAccept(ok -> {
            if (ok) {
                player.getScheduler().runDelayed(this, t -> this.arrived(player, to, index), null, 20L);
            } else if (attempt < 5) {
                this.move(player, to, index, attempt + 1);
            } else {
                this.event("error", ",\"message\":\"teleport failed\"");
            }
        }), null, 10L);
    }

    private void arrived(final Player player, final Location at, final int index) {
        player.setGameMode(GameMode.SURVIVAL);
        player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 4));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SATURATION, PotionEffect.INFINITE_DURATION, 0));
        player.addPotionEffect(new PotionEffect(PotionEffectType.FIRE_RESISTANCE, PotionEffect.INFINITE_DURATION, 0));
        // 錯開每位玩家的動作，不要全部集中在同一個 tick
        player.getScheduler().runAtFixedRate(this, task -> this.act(player, at), null, 1L + index * 7 % ACTION_TICKS, ACTION_TICKS);
        final int count = this.placed.incrementAndGet();
        if (count == this.expected) {
            this.event("placed", ",\"players\":" + count);
        }
    }

    /** 固定的動作：挖一個方塊（會觸發事件並掉落物品）、打開一次箱子。 */
    private void act(final Player player, final Location at) {
        if (player.getWorld() != at.getWorld() || player.getLocation().distanceSquared(at) > 40 * 40) {
            player.teleportAsync(at);
            return;
        }
        final Block block = at.clone().add(-1, 0, 0).getBlock();
        if (block.isEmpty()) {
            block.setType(Material.DIRT);
            player.breakBlock(block);
        }
        player.getInventory().clear();
        if (!this.town) {
            final Block chest = at.clone().add(-1, 0, -1).getBlock();
            if (chest.getState(false) instanceof final Container container) {
                player.openInventory(container.getInventory());
                player.getScheduler().runDelayed(this, task -> player.closeInventory(), null, 10L);
            }
        }
    }
}
