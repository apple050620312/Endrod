package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.apple050620312.lightcone.benchmark.scenario.Command.Type;
import io.github.apple050620312.lightcone.benchmark.scenario.Coordinator.Operation;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * 每個指令實際做的事。在外掛自己的執行緒上執行，可以等待；碰世界與實體的部分都交給 {@link ServerOps}。
 * 同一時間只有一個流程，下一個流程一定在前一個結束或被中斷之後才開始。
 */
public final class Flows {

    interface Progress {
        void report(int done, int total);
    }

    private static final int CHUNK_WINDOW = 16;
    private static final int SPAWN_WINDOW = 8;
    private static final int SPAWN_BATCH = 64;
    private static final double POSITION_TOLERANCE = 2.0;
    /** 目前位置周圍多少區塊內的布置要在每次檢查時重新掃描。 */
    private static final int RESCAN_CHUNKS = 6;
    /** region 停住時，最多等多久量測時段結束後的那個 tick。 */
    private static final long CLOSE_GRACE_MS = 15_000L;

    /** 一位玩家與目前應在的位置。 */
    private record Bot(String name, int group, int index) {}

    private final ScenarioPlan plan;
    private final Scenario scenario;
    private final ServerOps ops;
    private final RunClock clock;
    private final RunFiles files;
    private final List<Bot> bots = new ArrayList<>();

    private String structureSha256;
    private final List<String> chunkDigests = new ArrayList<>();
    private boolean playersReady;
    private boolean manifestWritten;
    /** 每一組目前的中心區塊；還沒布置時為 {@code null}。 */
    private final Integer[] centers;
    /** 組別 → 每一種生物目前的清單。 */
    private final List<List<List<ServerOps.Mob>>> mobs = new ArrayList<>();
    private final SiteCounter[] sites = new SiteCounter[2];
    private final Map<String, Integer> trackedItems = new LinkedHashMap<>();

    public Flows(final ScenarioPlan plan, final ServerOps ops, final RunClock clock, final Path runDir, final String runId) {
        this.plan = plan;
        this.scenario = plan.scenario();
        this.ops = ops;
        this.clock = clock;
        this.files = new RunFiles(runDir, runId);
        this.centers = new Integer[this.scenario.groups().size()];
        for (int g = 0; g < this.scenario.groups().size(); ++g) {
            for (int i = 0; i < this.scenario.groups().get(g).players(); ++i) {
                this.bots.add(new Bot(String.format("b%04d", this.bots.size()), g, i));
            }
            final List<List<ServerOps.Mob>> types = new ArrayList<>();
            this.scenario.mobs().mix().forEach(entry -> types.add(new ArrayList<>()));
            this.mobs.add(types);
        }
    }

    Scenario scenario() {
        return this.scenario;
    }

    String serverKind() {
        return this.ops.serverKind();
    }

    void cancelAll() {
        this.ops.cancelAll();
    }

    /** 在回覆 {@code measuring} 之前排定計數時段。 */
    void arm(final Command command) {
        for (final SiteCounter site : this.activeSites()) {
            site.arm(command.measureStartT(), command.measureEndT());
        }
    }

    void run(final Operation op, final JsonObject event, final Progress progress) throws InterruptedException {
        final Command command = op.command;
        final long from = command.type() == Type.MEASURE ? command.measureEndT() : this.clock.now();
        final Waiter waiter = new Waiter(op, from + command.type().seconds * 1000L);
        switch (command.type()) {
            case BUILD -> this.build(waiter, event, progress);
            case PREPARE -> this.prepare(waiter, command, event, progress);
            case STEP -> this.step(waiter, command, event, progress);
            case CHECK -> this.check(waiter, command, event);
            case MEASURE -> this.measure(waiter, command, event);
            case FINISH -> this.finish(waiter);
            case ABORT -> this.ops.cancelAll();
        }
    }

    private void build(final Waiter waiter, final JsonObject event, final Progress progress) throws InterruptedException {
        waiter.await(this.ops.applyWorldRules(this.scenario));
        final String sha = this.scanAll(waiter, this.ops::place, progress, true);
        event.addProperty("structureSha256", sha);
    }

    private void prepare(final Waiter waiter, final Command command, final JsonObject event, final Progress progress) throws InterruptedException {
        waiter.await(this.ops.applyWorldRules(this.scenario));
        final String sha = this.scanAll(waiter, this.ops::scan, progress, false);
        if (!sha.equals(command.structureSha256())) {
            throw new BenchException(ErrorCode.STRUCTURE_MISMATCH, "結構雜湊是 " + sha + "，和指令帶的不同");
        }
        this.structureSha256 = sha;
        event.addProperty("structureSha256", sha);
    }

    private String scanAll(final Waiter waiter, final Function<ChunkPlan, CompletableFuture<ChunkPlan.Scan>> action,
                           final Progress progress, final boolean built) throws InterruptedException {
        final List<ChunkPlan.Scan> scans = waiter.awaitEach(this.plan.chunks(), CHUNK_WINDOW, action, progress);
        this.chunkDigests.clear();
        for (final ChunkPlan.Scan scan : scans) {
            if (scan.difference() != null) {
                throw new BenchException(ErrorCode.STRUCTURE_MISMATCH, (built ? "放置後的方塊不符：" : "世界裡的方塊不符：") + scan.difference());
            }
            this.chunkDigests.add(scan.digest());
        }
        return ChunkPlan.combine(this.chunkDigests);
    }

    // ------------------------------------------------------------ step

    private void step(final Waiter waiter, final Command command, final JsonObject event, final Progress progress) throws InterruptedException {
        final Scenario.Step step = this.scenario.steps().get(command.scenarioStep());
        if (this.ops.onlinePlayers() != this.bots.size()) {
            throw new BenchException(ErrorCode.TELEPORT_FAILED, "應有 " + this.bots.size() + " 位玩家，實際 " + this.ops.onlinePlayers() + " 位");
        }

        // 換位置的組：趁區塊還載入時先移除舊的生物，否則會跟著舊區塊存檔，回到同一個距離時又出現
        final boolean[] moved = new boolean[this.centers.length];
        for (int g = 0; g < this.centers.length; ++g) {
            final int center = this.plan.centerChunkX(g, step);
            moved[g] = this.centers[g] == null || this.centers[g] != center;
            if (moved[g] && this.centers[g] != null) {
                this.leave(waiter, g);
            }
            this.centers[g] = center;
        }

        if (!this.playersReady) {
            this.setupPlayers(waiter);
        }
        final List<Bot> travellers = this.bots.stream().filter(bot -> moved[bot.group()]).toList();
        final List<Boolean> arrived = waiter.awaitEach(travellers, travellers.size() + 1, bot -> this.ops.teleport(bot.name(), this.home(bot)), null);
        for (int i = 0; i < arrived.size(); ++i) {
            if (!arrived.get(i)) {
                throw new BenchException(ErrorCode.TELEPORT_FAILED, travellers.get(i).name() + " 傳送失敗");
            }
        }

        for (int g = 0; g < this.centers.length; ++g) {
            if (this.plan.hasMobs(g)) {
                this.adjustMobs(waiter, g, step, progress);
            }
        }
        this.startRigs(waiter);
        if (this.scenario.id().equals("S8") && !this.manifestWritten) {
            this.writeManifest(waiter);
        }
        event.addProperty("step", command.step());
        event.addProperty("entities", this.allMobs().size());
        event.addProperty("players", this.ops.onlinePlayers());
    }

    private void leave(final Waiter waiter, final int group) throws InterruptedException {
        for (final List<ServerOps.Mob> type : this.mobs.get(group)) {
            waiter.await(this.ops.remove(List.copyOf(type)));
            type.clear();
        }
        if (group < this.sites.length && this.sites[group] != null) {
            this.ops.stopRigs(this.sites[group]);
            this.sites[group] = null;
        }
    }

    private void setupPlayers(final Waiter waiter) throws InterruptedException {
        final Scenario.ItemDrop drop = this.scenario.drop();
        int total = 0;
        for (final Bot bot : this.bots) {
            total += waiter.await(this.ops.setupPlayer(bot.name(), this.scenario.creative(), bot.group() == 2 ? drop : null));
        }
        if (drop != null) {
            this.trackedItems.put(drop.item(), total);
        }
        this.playersReady = true;
    }

    private void adjustMobs(final Waiter waiter, final int group, final Scenario.Step step, final Progress progress) throws InterruptedException {
        final int[] wanted = this.plan.mobCounts(step);
        final int center = this.centers[group];
        /** 同一批的生物在同一個區塊。 */
        record Batch(int type, int chunkX, int chunkZ, List<MobSpec> specs) {}
        final List<Batch> batches = new ArrayList<>();
        for (int type = 0; type < wanted.length; ++type) {
            final List<ServerOps.Mob> present = this.mobs.get(group).get(type);
            if (present.size() > wanted[type]) {
                final List<ServerOps.Mob> surplus = present.subList(wanted[type], present.size());
                waiter.await(this.ops.remove(List.copyOf(surplus)));
                surplus.clear();
            }
            final Map<Long, List<MobSpec>> byChunk = new LinkedHashMap<>();
            for (int ordinal = present.size(); ordinal < wanted[type]; ++ordinal) {
                final MobSpec spec = this.plan.mob(group, type, ordinal, center);
                byChunk.computeIfAbsent((long) spec.at().chunkX() << 32 | spec.at().chunkZ() & 0xFFFFFFFFL, k -> new ArrayList<>()).add(spec);
            }
            for (final List<MobSpec> specs : byChunk.values()) {
                final Position first = specs.getFirst().at();
                for (int i = 0; i < specs.size(); i += SPAWN_BATCH) {
                    batches.add(new Batch(type, first.chunkX(), first.chunkZ(), specs.subList(i, Math.min(specs.size(), i + SPAWN_BATCH))));
                }
            }
        }
        final List<List<ServerOps.Mob>> spawned = waiter.awaitEach(batches, SPAWN_WINDOW, b -> this.ops.spawn(b.chunkX(), b.chunkZ(), b.specs()), progress);
        for (int i = 0; i < batches.size(); ++i) {
            this.mobs.get(group).get(batches.get(i).type()).addAll(spawned.get(i));
        }
    }

    private void startRigs(final Waiter waiter) throws InterruptedException {
        for (int g = 0; g < this.sites.length; ++g) {
            final RigPlan rigs = this.plan.rigs(g, this.centers[g]);
            if (rigs == null || this.sites[g] != null) {
                continue;
            }
            final SiteCounter counter = new SiteCounter(rigs);
            this.sites[g] = counter;
            this.trackedItems.merge(rigs.hopperItem(), waiter.await(this.ops.startRigs(counter)), Integer::sum);
        }
    }

    private void writeManifest(final Waiter waiter) throws InterruptedException {
        // 數量取自各執行緒放入後當場清點的結果，再和參數核對，兩邊都對才寫
        final Scenario.Rigs rigs = this.scenario.rigs();
        final Scenario.ItemDrop drop = this.scenario.drop();
        final Map<String, Integer> expected = new LinkedHashMap<>();
        expected.put(drop.item(), this.scenario.groups().get(2).players() * drop.stacksPerPlayer() * drop.stackCount());
        expected.put(rigs.hopperItem(), 2 * rigs.hoppers() * rigs.hopperItemsPerRig());
        if (!this.trackedItems.equals(expected)) {
            throw new BenchException(ErrorCode.INTERNAL, "放入世界的物品是 " + this.trackedItems + "，應為 " + expected);
        }
        final List<ServerOps.Mob> all = this.allMobs();
        final int alive = waiter.await(this.ops.countAlive(all));
        if (alive != all.size() || alive != 2 * this.scenario.steps().getFirst().entityCount()) {
            throw new BenchException(ErrorCode.SPAWN_FAILED, "應有 " + all.size() + " 隻生物，實際 " + alive + " 隻");
        }
        final List<RunFiles.TrackedMob> tracked = new ArrayList<>();
        for (int g = 0; g < 2; ++g) {
            final String site = this.scenario.groups().get(g).name();
            this.mobs.get(g).forEach(type -> type.forEach(mob -> tracked.add(new RunFiles.TrackedMob(mob.uuid().toString(), mob.type(), site))));
        }
        this.files.writeManifest(this.clock.now(), this.trackedItems, tracked);
        this.manifestWritten = true;
    }

    // ------------------------------------------------------------ check

    private void check(final Waiter waiter, final Command command, final JsonObject event) throws InterruptedException {
        final Checks checks = new Checks();
        final String actual = this.rescan(waiter);
        checks.add("structure_hash", this.structureSha256, actual, this.structureSha256.equals(actual));
        this.checkPlayers(checks);

        final List<Position> positions = waiter.awaitEach(this.bots, this.bots.size(), bot -> this.ops.position(bot.name()), null);
        int inPlace = 0;
        for (int i = 0; i < positions.size(); ++i) {
            if (positions.get(i) != null && this.plan.playerOffset(positions.get(i), this.home(this.bots.get(i))) <= POSITION_TOLERANCE) {
                ++inPlace;
            }
        }
        checks.add("positions", this.bots.size(), inPlace, inPlace == this.bots.size());

        if (!this.scenario.id().equals("S1b")) {
            this.checkMobs(waiter, checks);
        }
        if (this.scenario.id().equals("S2") || this.scenario.id().equals("S8")) {
            if (this.ops.hasRegions()) {
                final boolean separate = !waiter.await(this.ops.sameRegion(this.centers[0], this.centers[1]));
                checks.add("groups_separate", true, separate, separate);
            } else {
                checks.add("groups_separate", true, null, null);
            }
        }
        if (this.scenario.rigs() != null) {
            final int total = this.activeSites().stream().mapToInt(site -> site.plan().size()).sum();
            final int running = this.activeSites().stream().mapToInt(SiteCounter::running).sum();
            checks.add("rigs_running", total, running, running == total);
        }
        event.addProperty("step", command.step());
        event.add("checks", checks.rows);
        event.addProperty("pass", checks.pass);
    }

    /**
     * 只重新掃描玩家附近、而且已經載入的區塊。其他區塊沒有載入就不會改變，沿用 prepare 的結果；
     * 為了檢查去載入它們反而會改變 region 的範圍。
     */
    private String rescan(final Waiter waiter) throws InterruptedException {
        final List<Integer> nearby = new ArrayList<>();
        for (int i = 0; i < this.plan.chunks().size(); ++i) {
            final ChunkPlan chunk = this.plan.chunks().get(i);
            if (Arrays.stream(this.centers).anyMatch(center -> Math.abs(chunk.chunkX() - center) <= RESCAN_CHUNKS)) {
                nearby.add(i);
            }
        }
        final List<ChunkPlan.Scan> scans = waiter.awaitEach(nearby, CHUNK_WINDOW, i -> this.ops.scanIfLoaded(this.plan.chunks().get(i)), null);
        final List<String> digests = new ArrayList<>(this.chunkDigests);
        for (int i = 0; i < nearby.size(); ++i) {
            if (scans.get(i) != null) {
                digests.set(nearby.get(i), scans.get(i).digest());
            }
        }
        return ChunkPlan.combine(digests);
    }

    private void checkPlayers(final Checks checks) {
        final int online = this.ops.onlinePlayers();
        checks.add("player_count", this.bots.size(), online, online == this.bots.size());
    }

    private void checkMobs(final Waiter waiter, final Checks checks) throws InterruptedException {
        final List<ServerOps.Mob> all = this.allMobs();
        final int alive = waiter.await(this.ops.countAlive(all));
        checks.add("entity_count", all.size(), alive, Math.abs(alive - all.size()) <= all.size() * this.scenario.entityCountTolerance());
    }

    // ------------------------------------------------------------ measure

    private void measure(final Waiter waiter, final Command command, final JsonObject event) throws InterruptedException {
        final List<CompletableFuture<?>> pending = new ArrayList<>();
        final List<CompletableFuture<Boolean>> teleports = new ArrayList<>();
        if (this.scenario.churn() != null) {
            for (final ChurnSchedule.Entry entry : ChurnSchedule.create(this.scenario.churn(), this.scenario.drop(), command.measureStartT(), command.measureEndT())) {
                this.clock.sleepUntil(entry.t());
                waiter.checkCancelled();
                this.churn(entry.action(), pending, teleports);
            }
        }
        this.clock.sleepUntil(command.measureEndT());
        waiter.checkCancelled();

        final List<SiteCounter> active = this.activeSites();
        final long giveUp = command.measureEndT() + CLOSE_GRACE_MS;
        while (this.clock.now() < giveUp && !active.stream().allMatch(SiteCounter::closed)) {
            this.clock.sleepUntil(Math.min(giveUp, this.clock.now() + 50L));
        }
        final int lines = active.isEmpty() ? 0 : this.files.appendRigs(this.clock.now(), command.step(), active);

        for (final CompletableFuture<?> action : pending) {
            waiter.await(action);
        }
        for (final CompletableFuture<Boolean> teleport : teleports) {
            // 玩家中途離線由 player_count 回報，還在線上卻傳送失敗才是錯誤
            if (!waiter.await(teleport) && this.ops.onlinePlayers() == this.bots.size()) {
                throw new BenchException(ErrorCode.TELEPORT_FAILED, "量測期間有 shuttle 傳送失敗");
            }
        }
        final Checks checks = new Checks();
        this.checkPlayers(checks);
        if (this.scenario.id().equals("S2") || this.scenario.id().equals("S3")) {
            this.checkMobs(waiter, checks);
        }
        event.addProperty("step", command.step());
        event.add("checks", checks.rows);
        final JsonObject written = new JsonObject();
        written.addProperty("rigs", lines);
        event.add("lines", written);
        event.addProperty("pass", checks.pass);
    }

    private void churn(final ChurnSchedule.Action action, final List<CompletableFuture<?>> pending, final List<CompletableFuture<Boolean>> teleports) {
        for (final Bot bot : this.bots) {
            if (bot.group() != 2) {
                continue;
            }
            switch (action) {
                case APART -> teleports.add(this.ops.teleport(bot.name(), this.home(bot)));
                case BRIDGE -> teleports.add(this.ops.teleport(bot.name(), ScenarioPlan.playerPosition(
                    this.centers[0] + this.scenario.churn().bridgeOffsetsChunks().get(bot.index()), bot.index())));
                case DROP -> pending.add(this.ops.dropStack(bot.name(), this.scenario.drop().item()));
            }
        }
    }

    private void finish(final Waiter waiter) throws InterruptedException {
        for (int g = 0; g < this.sites.length; ++g) {
            if (this.sites[g] != null) {
                this.ops.stopRigs(this.sites[g]);
            }
        }
        waiter.await(this.ops.itemsSettled());
        this.ops.cancelAll();
    }

    // ------------------------------------------------------------ 共用

    private Position home(final Bot bot) {
        return ScenarioPlan.playerPosition(this.centers[bot.group()], bot.index());
    }

    private List<ServerOps.Mob> allMobs() {
        return this.mobs.stream().flatMap(List::stream).flatMap(List::stream).toList();
    }

    private List<SiteCounter> activeSites() {
        return Arrays.stream(this.sites).filter(java.util.Objects::nonNull).toList();
    }

    private static final class Checks {
        private final JsonArray rows = new JsonArray();
        private boolean pass = true;

        void add(final String name, final Object expected, final Object actual, final Boolean ok) {
            final JsonObject row = new JsonObject();
            row.addProperty("name", name);
            put(row, "expected", expected);
            put(row, "actual", actual);
            row.addProperty("pass", ok);
            this.rows.add(row);
            this.pass &= ok == null || ok;
        }

        private static void put(final JsonObject row, final String key, final Object value) {
            switch (value) {
                case null -> row.add(key, com.google.gson.JsonNull.INSTANCE);
                case final Number number -> row.addProperty(key, number);
                case final Boolean bool -> row.addProperty(key, bool);
                default -> row.addProperty(key, value.toString());
            }
        }
    }

    /** 有期限、可以中斷的等待。 */
    private final class Waiter {

        private final Operation op;
        private final long deadlineT;

        Waiter(final Operation op, final long deadlineT) {
            this.op = op;
            this.deadlineT = deadlineT;
        }

        void checkCancelled() throws InterruptedException {
            if (this.op.cancelled) {
                throw new InterruptedException();
            }
        }

        <T> T await(final CompletableFuture<T> future) throws InterruptedException {
            this.checkCancelled();
            try {
                return future.get(Flows.this.clock.millisUntil(this.deadlineT), TimeUnit.MILLISECONDS);
            } catch (final TimeoutException e) {
                throw new BenchException(ErrorCode.TIMEOUT, this.op.command.type() + " 等不到伺服器完成工作", false, e);
            } catch (final ExecutionException e) {
                if (e.getCause() instanceof final BenchException known) {
                    throw known;
                }
                throw new BenchException(ErrorCode.INTERNAL, "伺服器上的工作失敗：" + e.getCause(), false, e.getCause());
            }
        }

        /** 依序送出，同時最多 {@code window} 個未完成，結果的順序和輸入相同。 */
        <I, R> List<R> awaitEach(final Collection<I> items, final int window, final Function<I, CompletableFuture<R>> action,
                                 final Progress progress) throws InterruptedException {
            final List<R> out = new ArrayList<>(items.size());
            final Deque<CompletableFuture<R>> running = new ArrayDeque<>();
            final int every = Math.max(1, Math.ceilDiv(items.size(), 10));
            final java.util.Iterator<I> iterator = items.iterator();
            while (iterator.hasNext() || !running.isEmpty()) {
                while (iterator.hasNext() && running.size() < window) {
                    this.checkCancelled();
                    running.add(action.apply(iterator.next()));
                }
                out.add(this.await(running.remove()));
                if (progress != null && out.size() % every == 0) {
                    progress.report(out.size(), items.size());
                }
            }
            return out;
        }
    }
}
