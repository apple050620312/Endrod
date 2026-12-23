package io.github.apple050620312.lightcone.benchmark.scenario.server;

import io.github.apple050620312.lightcone.benchmark.scenario.BenchException;
import io.github.apple050620312.lightcone.benchmark.scenario.BlockPos;
import io.github.apple050620312.lightcone.benchmark.scenario.ChunkPlan;
import io.github.apple050620312.lightcone.benchmark.scenario.ErrorCode;
import io.github.apple050620312.lightcone.benchmark.scenario.MobSpec;
import io.github.apple050620312.lightcone.benchmark.scenario.Position;
import io.github.apple050620312.lightcone.benchmark.scenario.RigPlan;
import io.github.apple050620312.lightcone.benchmark.scenario.RunClock;
import io.github.apple050620312.lightcone.benchmark.scenario.Scenario;
import io.github.apple050620312.lightcone.benchmark.scenario.ServerOps;
import io.github.apple050620312.lightcone.benchmark.scenario.SiteCounter;
import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Difficulty;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Repeater;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

/** 只使用 Paper API 的實作。沒有 region 的伺服器也有同一組排程器，所以不需要分開處理。 */
final class PaperOps implements ServerOps {

    private static final int HOPPER_SLOTS = 5;
    /** 掉落物連續這麼多 tick 沒有移動，就當作不會再動。 */
    private static final int STILL_TICKS = 20;

    private record SpawnedMob(Entity entity, UUID uuid, String type) implements Mob {}

    private final Plugin plugin;
    private final RunClock clock;
    private final TrackedHoppers hoppers;
    private final Consumer<Throwable> onTickFailure;
    private final World world;
    private final String kind;
    private final Map<String, BlockData> blockData = new ConcurrentHashMap<>();
    private final Map<SiteCounter, ScheduledTask> samplers = new ConcurrentHashMap<>();
    private final Queue<Item> dropped = new ConcurrentLinkedQueue<>();
    private volatile boolean stopped;

    PaperOps(final Plugin plugin, final RunClock clock, final TrackedHoppers hoppers, final Consumer<Throwable> onTickFailure) {
        this.plugin = plugin;
        this.clock = clock;
        this.hoppers = hoppers;
        this.onTickFailure = onTickFailure;
        this.world = Bukkit.getWorlds().getFirst();
        this.kind = switch (ServerBuildInfo.buildInfo().brandId().asString()) {
            case "papermc:paper" -> "paper";
            case "papermc:folia" -> "folia";
            case "canvasmc:canvas" -> "canvas";
            case "lightcone:lightcone" -> "lightcone";
            default -> throw new IllegalStateException("不認得的伺服器：" + ServerBuildInfo.buildInfo().brandId().asString());
        };
    }

    @Override
    public String serverKind() {
        return this.kind;
    }

    @Override
    public void validate(final Scenario scenario) {
        for (final Scenario.MixEntry entry : scenario.mobs().mix()) {
            final Class<? extends Entity> type = entityType(entry.type()).getEntityClass();
            if (type == null || !LivingEntity.class.isAssignableFrom(type) || Player.class.isAssignableFrom(type)) {
                throw new IllegalArgumentException(entry.type() + " 不是可以生成的生物");
            }
        }
        if (scenario.rigs() != null) {
            // 兩個漏斗共 10 格，計數的漏斗要一直有東西可搬，另一個要一直有空位
            final int capacity = (2 * HOPPER_SLOTS - 1) * material(scenario.rigs().hopperItem()).getMaxStackSize();
            if (scenario.rigs().hopperItemsPerRig() > capacity) {
                throw new IllegalArgumentException("hopperItemsPerRig 超過兩個漏斗能循環的上限 " + capacity);
            }
        }
        if (scenario.drop() != null && scenario.drop().stackCount() > material(scenario.drop().item()).getMaxStackSize()) {
            throw new IllegalArgumentException("itemDrop.stackCount 超過一疊的上限");
        }
    }

    private static EntityType entityType(final String id) {
        final EntityType type = Registry.ENTITY_TYPE.get(NamespacedKey.fromString(id));
        if (type == null) {
            throw new IllegalArgumentException("沒有這種生物：" + id);
        }
        return type;
    }

    private static Material material(final String id) {
        final Material material = Material.matchMaterial(id);
        if (material == null || !material.isItem()) {
            throw new IllegalArgumentException("沒有這種物品：" + id);
        }
        return material;
    }

    // ------------------------------------------------------------ 世界

    @Override
    public CompletableFuture<Void> applyWorldRules(final Scenario scenario) {
        final CompletableFuture<Void> out = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().execute(this.plugin, () -> this.complete(out, () -> {
            if (this.world.getViewDistance() != scenario.viewDistance() || this.world.getSimulationDistance() != scenario.simulationDistance()) {
                throw new BenchException(ErrorCode.SCENARIO_MISMATCH, "伺服器的視距／模擬距離是 " + this.world.getViewDistance() + "／"
                    + this.world.getSimulationDistance() + "，情境要求 " + scenario.viewDistance() + "／" + scenario.simulationDistance());
            }
            this.world.setGameRule(GameRules.ADVANCE_TIME, false);
            this.world.setGameRule(GameRules.ADVANCE_WEATHER, false);
            this.world.setGameRule(GameRules.SPAWN_MOBS, false);
            this.world.setGameRule(GameRules.SPAWN_MONSTERS, false);
            this.world.setGameRule(GameRules.SPAWN_PATROLS, false);
            this.world.setGameRule(GameRules.SPAWN_PHANTOMS, false);
            this.world.setGameRule(GameRules.SPAWN_WANDERING_TRADERS, false);
            this.world.setGameRule(GameRules.SPAWN_WARDENS, false);
            this.world.setGameRule(GameRules.RAIDS, false);
            this.world.setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
            this.world.setGameRule(GameRules.MOB_GRIEFING, false);
            this.world.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
            this.world.setGameRule(GameRules.MAX_ENTITY_CRAMMING, scenario.mobs().maxEntityCramming());
            this.world.setDifficulty(Difficulty.valueOf(scenario.difficulty().toUpperCase(Locale.ROOT)));
            this.world.setTime(scenario.timeOfDay());
            this.world.setStorm(false);
            this.world.setThundering(false);
            return null;
        }));
        return out;
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> place(final ChunkPlan plan) {
        return this.inChunk(plan.chunkX(), plan.chunkZ(), chunk -> {
            if (plan.floor()) {
                final int x = plan.chunkX() * 16;
                final int z = plan.chunkZ() * 16;
                for (final int[] at : new int[][] {{0, 0}, {15, 0}, {0, 15}, {15, 15}, {7, 7}}) {
                    final int top = this.world.getHighestBlockYAt(x + at[0], z + at[1]);
                    if (top != ChunkPlan.GROUND_Y) {
                        throw new BenchException(ErrorCode.STRUCTURE_MISMATCH, "世界必須是空白的預設超平坦地形，(" + (x + at[0]) + ", "
                            + (z + at[1]) + ") 的地面高度是 " + top + "，應為 " + ChunkPlan.GROUND_Y);
                    }
                }
            }
            plan.expected().forEach((pos, data) -> {
                final Block block = this.block(pos);
                final BlockData wanted = this.data(data);
                if (!block.getBlockData().equals(wanted)) {
                    block.setBlockData(wanted, false);
                }
            });
            return chunk.getChunkSnapshot(false, false, false, false);
        }).thenCompose(snapshot -> this.digest(plan, snapshot));
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> scan(final ChunkPlan plan) {
        return this.inChunk(plan.chunkX(), plan.chunkZ(), chunk -> chunk.getChunkSnapshot(false, false, false, false))
            .thenCompose(snapshot -> this.digest(plan, snapshot));
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> scanIfLoaded(final ChunkPlan plan) {
        if (!this.world.isChunkLoaded(plan.chunkX(), plan.chunkZ())) {
            return CompletableFuture.completedFuture(null);
        }
        return this.inRegion(plan.chunkX(), plan.chunkZ(), () -> this.world.isChunkLoaded(plan.chunkX(), plan.chunkZ())
            ? this.world.getChunkAt(plan.chunkX(), plan.chunkZ()).getChunkSnapshot(false, false, false, false) : null)
            .thenCompose(snapshot -> snapshot == null ? CompletableFuture.completedFuture(null) : this.digest(plan, snapshot));
    }

    /** 快照是獨立的複本，雜湊不占用 tick 執行緒。 */
    private CompletableFuture<ChunkPlan.Scan> digest(final ChunkPlan plan, final ChunkSnapshot snapshot) {
        final CompletableFuture<ChunkPlan.Scan> out = new CompletableFuture<>();
        Bukkit.getAsyncScheduler().runNow(this.plugin, task ->
            this.complete(out, () -> plan.scan((x, y, z) -> snapshot.getBlockData(x & 15, y, z & 15).getAsString())));
        return out;
    }

    @Override
    public CompletableFuture<Boolean> sameRegion(final int chunkXA, final int chunkXB) {
        return this.inRegion(chunkXA, 0, () -> Bukkit.isOwnedByCurrentRegion(this.world, chunkXB, 0));
    }

    // ------------------------------------------------------------ 玩家

    @Override
    public int onlinePlayers() {
        return Bukkit.getOnlinePlayers().size();
    }

    /** 依名稱查詢的索引不保證能從其他執行緒讀，線上清單可以。 */
    private static Player online(final String name) {
        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equals(name)) {
                return player;
            }
        }
        return null;
    }

    @Override
    public CompletableFuture<Integer> setupPlayer(final String name, final boolean creative, final Scenario.ItemDrop drop) {
        final Player player = online(name);
        if (player == null) {
            return CompletableFuture.failedFuture(offline(name));
        }
        return this.onEntity(player, () -> {
            player.setGameMode(creative ? GameMode.CREATIVE : GameMode.SURVIVAL);
            player.setInvulnerable(true);
            final Inventory inventory = player.getInventory();
            inventory.clear();
            player.setItemOnCursor(null);
            if (drop == null) {
                return 0;
            }
            for (int slot = 0; slot < drop.stacksPerPlayer(); ++slot) {
                inventory.setItem(slot, new ItemStack(material(drop.item()), drop.stackCount()));
            }
            return count(inventory, material(drop.item()));
        }, () -> {
            throw offline(name);
        });
    }

    @Override
    public CompletableFuture<Boolean> teleport(final String name, final Position to) {
        final Player player = online(name);
        if (player == null || this.stopped) {
            return CompletableFuture.completedFuture(false);
        }
        return this.<CompletableFuture<Boolean>>onEntity(player, () -> player.teleportAsync(new Location(this.world, to.x(), to.y(), to.z(), 0F, 0F)),
            () -> CompletableFuture.completedFuture(false)).thenCompose(Function.identity());
    }

    @Override
    public CompletableFuture<Position> position(final String name) {
        final Player player = online(name);
        if (player == null) {
            return CompletableFuture.completedFuture(null);
        }
        return this.onEntity(player, () -> {
            final Location at = player.getLocation();
            return new Position(at.getX(), at.getY(), at.getZ());
        }, () -> null);
    }

    @Override
    public CompletableFuture<Void> dropStack(final String name, final String item) {
        final Player player = online(name);
        if (player == null) {
            return CompletableFuture.completedFuture(null);
        }
        return this.onEntity(player, () -> {
            final int slot = player.getInventory().first(material(item));
            if (slot >= 0) {
                final Item entity = player.dropItem(slot, Integer.MAX_VALUE, false, e -> {
                    // 站在同一格的其他玩家會先撿走，shuttle 很快就沒有東西可丟，所以指定只有原主人能撿
                    e.setOwner(player.getUniqueId());
                    // 直接落在腳邊；照一般方式往前拋會掉在撿不到的距離
                    e.setVelocity(new Vector());
                });
                if (entity != null) {
                    this.dropped.add(entity);
                }
            }
            return null;
        }, () -> null);
    }

    @Override
    public CompletableFuture<Void> itemsSettled() {
        final List<CompletableFuture<Void>> waits = new ArrayList<>();
        for (Item item = this.dropped.poll(); item != null; item = this.dropped.poll()) {
            waits.add(this.settled(item));
        }
        return CompletableFuture.allOf(waits.toArray(CompletableFuture[]::new));
    }

    private CompletableFuture<Void> settled(final Item item) {
        final CompletableFuture<Void> out = new CompletableFuture<>();
        final Vector[] last = new Vector[1];
        final int[] still = new int[1];
        final ScheduledTask scheduled = item.getScheduler().runAtFixedRate(this.plugin, task -> {
            try {
                final Vector now = item.getLocation().toVector();
                still[0] = now.equals(last[0]) ? still[0] + 1 : 0;
                last[0] = now;
                if (!item.isValid() || item.isOnGround() || still[0] >= STILL_TICKS) {
                    task.cancel();
                    out.complete(null);
                }
            } catch (final Throwable e) {
                task.cancel();
                out.completeExceptionally(e);
            }
        }, () -> out.complete(null), 1L, 1L);
        if (scheduled == null) {
            out.complete(null);
        }
        return out;
    }

    private static int count(final Inventory inventory, final Material material) {
        int out = 0;
        for (final ItemStack stack : inventory.getContents()) {
            if (stack != null && stack.getType() == material) {
                out += stack.getAmount();
            }
        }
        return out;
    }

    private static BenchException offline(final String name) {
        return new BenchException(ErrorCode.TELEPORT_FAILED, name + " 不在線上");
    }

    // ------------------------------------------------------------ 生物

    @Override
    public CompletableFuture<List<Mob>> spawn(final int chunkX, final int chunkZ, final List<MobSpec> specs) {
        return this.inChunk(chunkX, chunkZ, chunk -> {
            final List<Mob> out = new ArrayList<>(specs.size());
            for (final MobSpec spec : specs) {
                final Location at = new Location(this.world, spec.at().x(), spec.at().y(), spec.at().z(), spec.yaw(), 0F);
                // randomizeData 為 false，不會有隨機的裝備、幼體或職業
                final Entity entity = this.world.spawn(at, entityType(spec.type()).getEntityClass(), false, this::configure);
                if (!entity.isInWorld()) {
                    throw new BenchException(ErrorCode.SPAWN_FAILED, "沒有成功生成 " + spec.type());
                }
                out.add(new SpawnedMob(entity, entity.getUniqueId(), spec.type()));
            }
            return out;
        });
    }

    private void configure(final Entity entity) {
        WorldGuard.mark(this.plugin, entity);
        entity.setPersistent(true);
        entity.setInvulnerable(true);
        if (entity instanceof final LivingEntity living) {
            living.setRemoveWhenFarAway(false);
            living.setCanPickupItems(false);
        }
    }

    @Override
    public CompletableFuture<Void> remove(final Collection<Mob> mobs) {
        return this.eachMob(mobs, entity -> {
            entity.remove();
            return true;
        }).thenAccept(removed -> {
            // 沒有移除到的生物可能已經隨區塊存檔，之後會再出現
            if (removed != mobs.size()) {
                throw new BenchException(ErrorCode.SPAWN_FAILED, "要移除 " + mobs.size() + " 隻生物，只找到 " + removed + " 隻");
            }
        });
    }

    @Override
    public CompletableFuture<Integer> countAlive(final Collection<Mob> mobs) {
        return this.eachMob(mobs, Entity::isValid);
    }

    /** 在各生物自己的執行緒上執行，回傳結果為 {@code true} 的數量。 */
    private CompletableFuture<Integer> eachMob(final Collection<Mob> mobs, final java.util.function.Predicate<Entity> action) {
        final CompletableFuture<Integer> out = new CompletableFuture<>();
        final AtomicInteger matched = new AtomicInteger();
        final AtomicInteger left = new AtomicInteger(mobs.size() + 1);
        final Runnable finished = () -> {
            if (left.decrementAndGet() == 0) {
                out.complete(matched.get());
            }
        };
        for (final Mob mob : mobs) {
            final Entity entity = ((SpawnedMob) mob).entity();
            final boolean scheduled = entity.getScheduler().execute(this.plugin, () -> {
                try {
                    if (!this.stopped && action.test(entity)) {
                        matched.incrementAndGet();
                    }
                    finished.run();
                } catch (final Throwable e) {
                    out.completeExceptionally(e);
                }
            }, finished, 1L);
            if (!scheduled) {
                finished.run();
            }
        }
        finished.run();
        return out;
    }

    // ------------------------------------------------------------ 裝置

    @Override
    public CompletableFuture<Integer> startRigs(final SiteCounter counter) {
        final RigPlan plan = counter.plan();
        final CompletableFuture<Integer> out = new CompletableFuture<>();
        this.inChunk(plan.chunkX(), 0, chunk -> {
            int total = 0;
            for (final RigPlan.Hopper hopper : plan.hoppers()) {
                total += this.fill(hopper, plan);
            }
            this.hoppers.add(counter);
            for (final RigPlan.Clock clock : plan.clocks()) {
                this.block(clock.starter()).setBlockData(this.data("minecraft:redstone_block"), true);
            }
            final int placed = total;
            // 同一個地點的時鐘週期相同，脈衝長度也相同
            Bukkit.getRegionScheduler().runDelayed(this.plugin, this.world, plan.chunkX(), 0, task -> this.complete(out, () -> {
                for (final RigPlan.Clock clock : plan.clocks()) {
                    this.block(clock.starter()).setBlockData(this.data("minecraft:smooth_stone"), true);
                }
                return placed;
            }), plan.clocks().getFirst().pulseTicks());
            this.samplers.put(counter, Bukkit.getRegionScheduler().runAtFixedRate(this.plugin, this.world, plan.chunkX(), 0,
                task -> this.sample(task, counter), 1L, 1L));
            return null;
        }).whenComplete((ignored, e) -> {
            if (e != null) {
                out.completeExceptionally(unwrap(e));
            }
        });
        return out;
    }

    private int fill(final RigPlan.Hopper hopper, final RigPlan plan) {
        final Material item = material(plan.hopperItem());
        final Inventory counted = ((Container) this.block(hopper.counted()).getState(false)).getInventory();
        final Inventory partner = ((Container) this.block(hopper.partner()).getState(false)).getInventory();
        if (!counted.isEmpty() || !partner.isEmpty()) {
            throw new BenchException(ErrorCode.STRUCTURE_MISMATCH, hopper.rigId() + " 一開始就有物品，世界不是剛還原的");
        }
        int left = plan.hopperItemsPerRig();
        for (final Inventory inventory : List.of(counted, partner)) {
            for (int slot = 0; slot < HOPPER_SLOTS && left > 0; ++slot) {
                final int amount = Math.min(left, item.getMaxStackSize());
                inventory.setItem(slot, new ItemStack(item, amount));
                left -= amount;
            }
        }
        return count(counted, item) + count(partner, item);
    }

    private void sample(final ScheduledTask task, final SiteCounter counter) {
        if (this.stopped) {
            task.cancel();
            return;
        }
        try {
            final RigPlan plan = counter.plan();
            boolean[] outputs = null;
            if (this.world.isChunkLoaded(plan.chunkX(), 0)) {
                outputs = new boolean[plan.clocks().size()];
                for (int i = 0; i < outputs.length; ++i) {
                    outputs[i] = this.block(plan.clocks().get(i).output()).getBlockData() instanceof final Repeater repeater && repeater.isPowered();
                }
            }
            counter.tick(this.clock.now(), outputs);
        } catch (final Throwable e) {
            task.cancel();
            this.onTickFailure.accept(e);
        }
    }

    @Override
    public void stopRigs(final SiteCounter counter) {
        final ScheduledTask task = this.samplers.remove(counter);
        if (task != null) {
            task.cancel();
        }
        this.hoppers.remove(counter);
    }

    @Override
    public void cancelAll() {
        this.stopped = true;
        List.copyOf(this.samplers.keySet()).forEach(this::stopRigs);
    }

    // ------------------------------------------------------------ 執行緒

    private Block block(final BlockPos pos) {
        return this.world.getBlockAt(pos.x(), pos.y(), pos.z());
    }

    private BlockData data(final String text) {
        return this.blockData.computeIfAbsent(text, Bukkit::createBlockData);
    }

    /** 載入區塊，再於擁有它的執行緒上執行。 */
    private <T> CompletableFuture<T> inChunk(final int x, final int z, final Function<Chunk, T> action) {
        final CompletableFuture<T> out = new CompletableFuture<>();
        this.world.getChunkAtAsync(x, z, true, false, chunk -> {
            if (chunk == null) {
                out.completeExceptionally(new BenchException(ErrorCode.INTERNAL, "載入不了區塊 (" + x + ", " + z + ")"));
            } else if (Bukkit.isOwnedByCurrentRegion(this.world, x, z)) {
                this.complete(out, () -> action.apply(chunk));
            } else {
                Bukkit.getRegionScheduler().execute(this.plugin, this.world, x, z, () -> this.complete(out, () -> action.apply(chunk)));
            }
        });
        return out;
    }

    private <T> CompletableFuture<T> inRegion(final int x, final int z, final Supplier<T> action) {
        final CompletableFuture<T> out = new CompletableFuture<>();
        Bukkit.getRegionScheduler().execute(this.plugin, this.world, x, z, () -> this.complete(out, action));
        return out;
    }

    private <T> CompletableFuture<T> onEntity(final Entity entity, final Supplier<T> action, final Supplier<T> gone) {
        final CompletableFuture<T> out = new CompletableFuture<>();
        if (!entity.getScheduler().execute(this.plugin, () -> this.complete(out, action), () -> this.complete(out, gone), 1L)) {
            this.complete(out, gone);
        }
        return out;
    }

    private <T> void complete(final CompletableFuture<T> out, final Supplier<T> action) {
        if (this.stopped) {
            out.cancel(false);
            return;
        }
        try {
            out.complete(action.get());
        } catch (final Throwable e) {
            out.completeExceptionally(e);
        }
    }

    private static Throwable unwrap(final Throwable e) {
        return e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
    }
}
