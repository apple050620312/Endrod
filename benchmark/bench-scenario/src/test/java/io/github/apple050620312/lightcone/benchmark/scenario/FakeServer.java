package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/** 記憶體裡的假伺服器，一條執行緒負責所有動作，另一條產生 tick。 */
final class FakeServer implements ServerOps, AutoCloseable {

    record FakeMob(UUID uuid, String type, Position at) implements Mob {}

    final Map<BlockPos, String> blocks = new ConcurrentHashMap<>();
    final Set<Mob> alive = ConcurrentHashMap.newKeySet();
    final Map<String, Position> players = new ConcurrentHashMap<>();
    final List<String> actions = new CopyOnWriteArrayList<>();
    final Set<String> hanging = ConcurrentHashMap.newKeySet();
    final Set<String> failing = ConcurrentHashMap.newKeySet();
    volatile boolean ticking = true;
    volatile boolean cancelled;

    private final RunClock clock;
    private final String kind;
    private final ExecutorService main = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
    private final List<SiteCounter> running = new CopyOnWriteArrayList<>();
    private final Thread ticker;

    FakeServer(final RunClock clock, final String kind) {
        this.clock = clock;
        this.kind = kind;
        this.ticker = Thread.ofPlatform().daemon().start(this::tickLoop);
    }

    private void tickLoop() {
        final Map<SiteCounter, Integer> ages = new HashMap<>();
        try {
            for (long t = this.clock.now(); ; t += 50) {
                this.clock.sleepUntil(t);
                if (!this.ticking) {
                    continue;
                }
                for (final SiteCounter site : this.running) {
                    final int age = ages.merge(site, 1, Integer::sum);
                    final boolean[] outputs = new boolean[site.plan().clocks().size()];
                    java.util.Arrays.fill(outputs, age % 20 >= 10);
                    site.tick(t, outputs);
                    for (int i = 0; age % 8 == 0 && i < site.plan().hoppers().size(); ++i) {
                        site.hopperMoved(i, 1);
                    }
                }
            }
        } catch (final InterruptedException e) {
            // 測試結束
        }
    }

    private <T> CompletableFuture<T> on(final String action, final Supplier<T> run) {
        this.actions.add(action);
        final String name = action.split(" ")[0];
        if (this.hanging.contains(name)) {
            return new CompletableFuture<>();
        }
        return CompletableFuture.supplyAsync(() -> {
            if (this.failing.contains(name)) {
                throw new IllegalStateException("故意失敗：" + name);
            }
            return run.get();
        }, this.main);
    }

    void join(final int count) {
        for (int i = 0; i < count; ++i) {
            this.players.put(String.format("b%04d", i), new Position(0, -60, 0));
        }
    }

    @Override
    public String serverKind() {
        return this.kind;
    }

    @Override
    public void validate(final Scenario scenario) {}

    @Override
    public CompletableFuture<Void> applyWorldRules(final Scenario scenario) {
        return this.on("rules", () -> null);
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> place(final ChunkPlan chunk) {
        return this.on("place", () -> {
            this.blocks.putAll(chunk.expected());
            return this.read(chunk);
        });
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> scan(final ChunkPlan chunk) {
        return this.on("scan", () -> this.read(chunk));
    }

    @Override
    public CompletableFuture<ChunkPlan.Scan> scanIfLoaded(final ChunkPlan chunk) {
        return this.on("rescan", () -> chunk.chunkX() % 2 == 0 ? null : this.read(chunk));
    }

    private ChunkPlan.Scan read(final ChunkPlan chunk) {
        return chunk.scan((x, y, z) -> this.blocks.getOrDefault(new BlockPos(x, y, z), "minecraft:stone"));
    }

    @Override
    public int onlinePlayers() {
        return this.players.size();
    }

    @Override
    public CompletableFuture<Integer> setupPlayer(final String name, final boolean creative, final Scenario.ItemDrop drop) {
        return this.on("setup " + name, () -> drop == null ? 0 : drop.stackCount() * drop.stacksPerPlayer());
    }

    @Override
    public CompletableFuture<Boolean> teleport(final String name, final Position to) {
        return this.on("teleport " + name + " " + to.chunkX(), () -> this.players.computeIfPresent(name, (k, v) -> to) != null);
    }

    @Override
    public CompletableFuture<Position> position(final String name) {
        return this.on("position", () -> this.players.get(name));
    }

    @Override
    public CompletableFuture<List<Mob>> spawn(final int chunkX, final int chunkZ, final List<MobSpec> specs) {
        return this.on("spawn", () -> {
            final List<Mob> out = new ArrayList<>();
            for (final MobSpec spec : specs) {
                if (spec.at().chunkX() != chunkX || spec.at().chunkZ() != chunkZ) {
                    throw new IllegalStateException("不在同一個區塊");
                }
                out.add(new FakeMob(UUID.randomUUID(), spec.type(), spec.at()));
            }
            this.alive.addAll(out);
            return out;
        });
    }

    @Override
    public CompletableFuture<Void> remove(final Collection<Mob> mobs) {
        return this.on("remove", () -> {
            mobs.forEach(this.alive::remove);
            return null;
        });
    }

    @Override
    public CompletableFuture<Integer> countAlive(final Collection<Mob> mobs) {
        return this.on("count", () -> (int) mobs.stream().filter(this.alive::contains).count());
    }

    @Override
    public CompletableFuture<Integer> startRigs(final SiteCounter counter) {
        return this.on("rigs " + counter.plan().chunkX(), () -> {
            this.running.add(counter);
            return counter.plan().hoppers().size() * counter.plan().hopperItemsPerRig();
        });
    }

    @Override
    public void stopRigs(final SiteCounter counter) {
        this.running.remove(counter);
    }

    @Override
    public CompletableFuture<Boolean> sameRegion(final int chunkXA, final int chunkXB) {
        return this.on("region", () -> Math.abs(chunkXA - chunkXB) < 90);
    }

    @Override
    public CompletableFuture<Void> dropStack(final String name, final String item) {
        return this.on("drop " + name, () -> null);
    }

    @Override
    public CompletableFuture<Void> itemsSettled() {
        return this.on("settle", () -> null);
    }

    @Override
    public void cancelAll() {
        this.cancelled = true;
        this.running.clear();
    }

    @Override
    public void close() {
        this.ticker.interrupt();
        this.main.shutdownNow();
    }
}
