package auditplay;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * 一般遊玩的情境：玩家分成幾群走動，各群有生物、戰鬥、紅石、漏斗與爆炸，並定期聚在一起再分開。
 *
 * <p>只用公開 API，而且遵守區域執行緒的規則，所以出現的違規都來自伺服器本身。
 * {@code -Daudit.seconds} 是情境長度。
 */
public final class AuditPlay extends JavaPlugin implements Listener {

    private static final int GROUPS = 5;
    private static final int FLOOR = -60;
    /** 相鄰兩群的距離：遠到各自成為一個區域，但有人站在正中間時會連成一個。 */
    private static final int SPACING = Integer.getInteger("audit.spacing", 800);
    private static final int SECONDS = Integer.getInteger("audit.seconds", 80);
    private static final int MOBS = Integer.getInteger("audit.mobs", 80);
    private static final int BOTS = Integer.getInteger("audit.bots", 20);

    private World world;
    private final AtomicInteger hops = new AtomicInteger();
    private final AtomicInteger spawned = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final List<Double> tps = java.util.Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicInteger pistons = new AtomicInteger();
    private final AtomicInteger hopperItems = new AtomicInteger();
    private boolean started;

    @EventHandler
    public void onHit(final EntityDamageByEntityEvent event) {
        this.hits.incrementAndGet();
    }

    @EventHandler
    public void onPiston(final BlockPistonExtendEvent event) {
        this.pistons.incrementAndGet();
    }

    @Override
    public void onEnable() {
        this.world = this.getServer().getWorlds().getFirst();
        this.getServer().getPluginManager().registerEvents(this, this);
        this.getServer().getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            if (!this.started && this.getServer().getOnlinePlayers().size() >= BOTS) {
                this.started = true;
                task.cancel();
                this.begin();
            }
        }, 20L, 5L);
    }

    /** 各群的位置。{@code spread} 是群與群的距離。 */
    private Location place(final int group, final int spread) {
        return new Location(this.world, 1000.5 + group * spread, FLOOR, 1000.5);
    }

    private void begin() {
        this.world.setGameRule(GameRules.ADVANCE_TIME, false);
        this.world.setTime(18000L);
        final List<Player> players = new ArrayList<>(this.getServer().getOnlinePlayers());
        for (int i = 0; i < players.size(); ++i) {
            final Player player = players.get(i);
            final int group = i % GROUPS;
            final int index = i;
            player.getScheduler().run(this, task -> {
                player.setGameMode(index % 2 == 0 ? GameMode.SURVIVAL : GameMode.CREATIVE);
                player.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 4));
                player.getInventory().addItem(new ItemStack(Material.IRON_SWORD), new ItemStack(Material.BREAD, 16));
            }, null);
            this.hop(player, this.place(group, SPACING));
            player.getScheduler().runAtFixedRate(this, task -> this.act(player), null, 60L + index, 7L);
            if (index < GROUPS - 1) {
                // 輪流站到兩群中間再離開：兩側先合併，之後分割
                final Location home = this.place(group, SPACING);
                final Location middle = home.clone().add(SPACING / 2.0, 0, 0);
                player.getScheduler().runAtFixedRate(this, task -> this.hop(player, middle), null, 160L + index * 40L, 400L);
                player.getScheduler().runAtFixedRate(this, task -> this.hop(player, home), null, 300L + index * 40L, 400L);
                continue;
            }
            // 平均每 12 秒換一次位置：到別群、靠近到會合併的距離，或回到原本的地方
            player.getScheduler().runAtFixedRate(this, task -> {
                final ThreadLocalRandom random = ThreadLocalRandom.current();
                this.hop(player, this.place(random.nextInt(GROUPS), random.nextBoolean() ? SPACING : 40).add(random.nextInt(-6, 7), 0, random.nextInt(-6, 7)));
            }, null, 200L + index * 11L, 240L);
        }
        for (int group = 0; group < GROUPS; ++group) {
            final int seed = group;
            final Location center = this.place(group, SPACING);
            this.getServer().getRegionScheduler().runDelayed(this, center, task -> {
                this.build(center);
                this.spawn(center, new Random(seed));
                this.repeat(center);
            }, 80L);
        }
        this.getServer().getAsyncScheduler().runAtFixedRate(this, task -> this.sample(), 20L, 2L, TimeUnit.SECONDS);
        this.getServer().getAsyncScheduler().runDelayed(this, task -> this.finish(), SECONDS, TimeUnit.SECONDS);
        this.getLogger().info("情境開始");
    }

    private void hop(final Player player, final Location target) {
        player.teleportAsync(target).thenAccept(done -> (done ? this.hops : this.failures).incrementAndGet());
    }

    /** 玩家的動作：打附近的生物、丟物品、射箭、丟終界珍珠。 */
    private void act(final Player player) {
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        for (final Entity entity : player.getNearbyEntities(4.0, 2.0, 4.0)) {
            if (entity instanceof LivingEntity living && !(entity instanceof Player)) {
                player.attack(living);
                break;
            }
        }
        final Location eye = player.getEyeLocation();
        final Vector direction = new Vector(random.nextDouble(-1.0, 1.0), 0.2, random.nextDouble(-1.0, 1.0));
        switch (random.nextInt(6)) {
            case 0 -> this.world.dropItem(eye, new ItemStack(Material.DIRT, 1 + random.nextInt(8)));
            case 1 -> player.launchProjectile(Arrow.class, direction.clone().multiply(2.0));
            case 2 -> player.launchProjectile(org.bukkit.entity.Snowball.class, direction);
            case 3 -> {
                if (random.nextInt(4) == 0) {
                    player.launchProjectile(org.bukkit.entity.EnderPearl.class, direction);
                }
            }
            case 4 -> player.getInventory().setItem(8, new ItemStack(Material.STONE, 1 + random.nextInt(32)));
            default -> player.swingMainHand();
        }
    }

    private void build(final Location center) {
        final Block origin = center.getBlock();
        // 中繼器時脈
        final int[][] ring = {{10, 10}, {11, 10}, {12, 10}, {12, 11}, {12, 12}, {11, 12}, {10, 12}, {10, 11}};
        for (final int[] cell : ring) {
            origin.getRelative(cell[0], 0, cell[1]).setType(Material.REDSTONE_WIRE);
        }
        this.repeater(origin.getRelative(11, 0, 10), BlockFace.WEST);
        this.repeater(origin.getRelative(11, 0, 12), BlockFace.EAST);
        origin.getRelative(10, 0, 8).setType(Material.STICKY_PISTON);
        // 漏斗把物品從箱子搬到箱子
        for (int i = 0; i < 6; ++i) {
            final Block base = origin.getRelative(-10 - i * 2, 0, 10);
            base.setType(Material.CHEST);
            base.getRelative(0, 1, 0).setType(Material.HOPPER);
            final Block top = base.getRelative(0, 2, 0);
            top.setType(Material.CHEST);
            final Chest chest = (Chest)top.getState();
            for (int slot = 0; slot < 20; ++slot) {
                chest.getBlockInventory().setItem(slot, new ItemStack(Material.COBBLESTONE, 64));
            }
            base.getRelative(0, 0, 2).setType(Material.FURNACE);
        }
        origin.getRelative(-10, 0, -10).setType(Material.WATER);
    }

    private void repeater(final Block block, final BlockFace facing) {
        final Repeater data = (Repeater)Material.REPEATER.createBlockData();
        ((Directional)data).setFacing(facing);
        data.setDelay(4);
        block.setBlockData(data);
    }

    private void spawn(final Location center, final Random random) {
        final EntityType[] types = {EntityType.HUSK, EntityType.VILLAGER, EntityType.COW, EntityType.SKELETON, EntityType.IRON_GOLEM, EntityType.CHICKEN, EntityType.WOLF, EntityType.SPIDER};
        for (int i = 0; i < MOBS; ++i) {
            final Location at = center.clone().add(random.nextInt(-14, 15), 1, random.nextInt(-14, 15));
            final Entity entity = this.world.spawnEntity(at, types[i % types.length]);
            if (entity instanceof LivingEntity living) {
                living.setRemoveWhenFarAway(false);
                living.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, PotionEffect.INFINITE_DURATION, 3));
            }
            this.spawned.incrementAndGet();
        }
        final Boat boat = this.world.spawn(center.clone().add(3, 1, 3), org.bukkit.entity.boat.OakBoat.class);
        boat.addPassenger(this.world.spawnEntity(boat.getLocation(), EntityType.COW));
        // 帶著乘客與單獨的實體往返別群
        boat.getScheduler().runAtFixedRate(this, task -> boat.teleportAsync(this.place(ThreadLocalRandom.current().nextInt(GROUPS), SPACING).add(3, 1, 3)), null, 150L, 190L);
        final Entity sheep = this.world.spawnEntity(center, EntityType.SHEEP);
        sheep.getScheduler().runAtFixedRate(this, task -> sheep.teleportAsync(this.place(ThreadLocalRandom.current().nextInt(GROUPS), 40)), null, 90L, 50L);
    }

    private void repeat(final Location center) {
        final Block origin = center.getBlock();
        this.getServer().getRegionScheduler().runAtFixedRate(this, center, task -> {
            final Block power = origin.getRelative(10, 0, 9);
            power.setType(power.getType() == Material.AIR ? Material.REDSTONE_BLOCK : Material.AIR);
            if (origin.getRelative(-10, 0, 10).getState() instanceof Chest chest) {
                this.hopperItems.accumulateAndGet(java.util.Arrays.stream(chest.getBlockInventory().getContents())
                    .mapToInt(item -> item == null ? 0 : item.getAmount()).sum(), Math::max);
            }
            origin.getRelative(9, 0, 10).setType(power.getType() == Material.AIR ? Material.STONE : Material.AIR);
        }, 20L, 37L);
        this.getServer().getRegionScheduler().runAtFixedRate(this, center,
            task -> this.world.createExplosion(center.clone().add(20, 1, -20), 2.0F, false, false), 100L, 130L);
    }

    /** 只有 LightCone 有這個計數。 */
    private static String counter(final String name) {
        try {
            return String.valueOf(Class.forName("lightcone.region.RegionCounters").getField(name).get(null));
        } catch (final ReflectiveOperationException ex) {
            return "不明";
        }
    }

    private void sample() {
        for (final Player player : this.getServer().getOnlinePlayers()) {
            player.getScheduler().run(this, task -> {
                final double[] values = this.getServer().getRegionTPS(player.getLocation());
                if (values != null && values.length != 0) {
                    this.tps.add(Math.min(20.0, values[0]));
                }
            }, null);
        }
    }

    private void finish() {
        final List<Double> sorted;
        synchronized (this.tps) {
            sorted = new ArrayList<>(this.tps);
        }
        sorted.sort(null);
        final double average = sorted.stream().mapToDouble(Double::doubleValue).average().orElse(-1.0);
        this.getLogger().info(String.format("生物 %d，傳送成功 %d、失敗 %d；玩家所在區域 5 秒 TPS 取樣 %d 次，平均 %.2f，最低 %.2f，第 5 百分位 %.2f",
            this.spawned.get(), this.hops.get(), this.failures.get(), sorted.size(), average, sorted.isEmpty() ? -1.0 : sorted.getFirst(),
            sorted.isEmpty() ? -1.0 : sorted.get(sorted.size() / 20)));
        // 沒有真的發生的事情不算測過
        this.getLogger().info("生物受擊 " + this.hits + " 次，活塞推出 " + this.pistons + " 次，單一漏斗最多搬了 " + this.hopperItems + " 個物品，區域合併 "
            + counter("MERGES") + " 次、分割 " + counter("SPLITS") + " 次");
        this.getLogger().info("AUDIT PLAY DONE");
    }
}
