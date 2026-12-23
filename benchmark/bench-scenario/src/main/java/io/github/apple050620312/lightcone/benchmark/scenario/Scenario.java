package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 已解析的 {@code scenario.json}。
 *
 * @param separationChunks S2 是 {@code controlSeparationChunks}；S1b、S3 由各 step 決定，這裡是 0
 * @param mobs S1b、S8 沒有床與工作站，也換算成同一種格式
 * @param rigs 只有 S3、S8
 * @param drop 只有 S8
 * @param churn 只有 S8
 */
public record Scenario(
    String id,
    int version,
    long seed,
    int viewDistance,
    int simulationDistance,
    List<Group> groups,
    boolean creative,
    Movement movement,
    int timeOfDay,
    String difficulty,
    int offsetChunks,
    int separationChunks,
    Mobs mobs,
    double entityCountTolerance,
    Rigs rigs,
    ItemDrop drop,
    Churn churn,
    List<Step> steps
) {

    private static final String MC_ID = "minecraft:[a-z0-9_]+";
    static final String VILLAGER = "minecraft:villager";

    public record Group(String name, int players) {}

    /** {@code sideBlocks} 為 0 代表站著不動。 */
    public record Movement(int sideBlocks) {}

    public record MixEntry(String type, int weightPct) {}

    public record Mobs(List<MixEntry> mix, int spreadChunks, int villagersPerPoiSet, int maxEntityCramming, boolean walled) {}

    public record Rigs(int clocks, int clockPeriodTicks, int hoppers, int hopperPeriodTicks, String hopperItem,
                       int hopperItemsPerRig, int towardOtherChunks, int offsetYBlocks) {}

    public record ItemDrop(String item, int stackCount, int stacksPerPlayer, int everySeconds) {}

    public record Churn(int apartSeconds, int bridgeSeconds, List<Integer> bridgeOffsetsChunks) {}

    /** {@code entityCount} 是每一組有生物的玩家周圍的數量。 */
    public record Step(int separationChunks, int entityCount) {}

    public int totalPlayers() {
        return this.groups.stream().mapToInt(Group::players).sum();
    }

    static Scenario parse(final String text) {
        final Json.Fields root = new Json.Fields(Json.parseObject(text), "");
        root.integer("schemaVersion", 1, 1);
        final String id = root.string("id", "S1b|S2|S3|S8");
        final int version = root.intValue("version", 1, Integer.MAX_VALUE);
        final long seed = root.integer("seed", 0, 9007199254740991L);
        for (final Json.Fields variant : root.objects("variants", 1, 16)) {
            if (variant.size() != 0) {
                throw new IllegalArgumentException("variants 必須已經套用，只能是 [{}]");
            }
        }
        root.string("stepOrder", id.equals("S3") ? "shuffled" : "listed");
        timing(root.object("timing"));

        final Json.Fields p = root.object("params");
        final Json.Fields distance = p.object("distance");
        final String profile = distance.string("profile", "D7-4|D7-3|D10-4");
        final int view = distance.intValue("viewDistance", 2, 32);
        final int simulation = distance.intValue("simulationDistance", 2, 32);
        distance.end();
        if (!profile.equals("D" + view + "-" + simulation)) {
            throw new IllegalArgumentException("params.distance 的距離和 profile 不一致");
        }
        final List<Group> groups = groups(p, switch (id) {
            case "S1b" -> List.of("groupA", "groupB");
            case "S2" -> List.of("hotspot", "control");
            case "S3" -> List.of("machine", "neighbor");
            default -> List.of("siteA", "siteB", "shuttle");
        });
        final boolean creative = p.string("gameMode", "creative|survival").equals("creative");
        final Movement movement = movement(p.object("movement"));
        final Json.Fields world = p.object("world");
        final int time = world.intValue("timeOfDay", 0, 23999);
        world.string("weather", "clear");
        final String difficulty = world.string("difficulty", "easy|normal|hard");
        world.end();
        final int offset = p.intValue("offsetChunks", 0, 15);

        int separation = 0;
        int fixedCount = 0;
        double tolerance = 0.0;
        Rigs rigs = null;
        ItemDrop drop = null;
        Churn churn = null;
        final Mobs mobs;
        switch (id) {
            case "S1b" -> {
                fixedCount = p.intValue("entitiesPerGroup", 0, 5000);
                mobs = new Mobs(mix(p), 5, 0, 0, false);
            }
            case "S2" -> {
                separation = p.intValue("controlSeparationChunks", 32, 256);
                mobs = mobLoad(p.object("mobLoad"));
                tolerance = p.number("entityCountTolerance", 0.0, 0.1);
            }
            case "S3" -> {
                fixedCount = p.intValue("machineEntityCount", 1, 100000);
                p.bool("machineCalibrated");
                mobs = mobLoad(p.object("mobLoad"));
                tolerance = p.number("entityCountTolerance", 0.0, 0.1);
                rigs = rigs(p.object("rigs"));
            }
            default -> {
                separation = p.intValue("separationChunks", 32, 256);
                rigs = rigs(p.object("rigs"));
                final Json.Fields tracked = p.object("trackedMobs");
                mobs = new Mobs(List.of(new MixEntry(tracked.string("type", MC_ID), 100)), 5, 0, 0, true);
                fixedCount = tracked.intValue("perSite", 1, 2000);
                tracked.end();
                final Json.Fields d = p.object("itemDrop");
                drop = new ItemDrop(d.string("item", MC_ID), d.intValue("stackCount", 1, 64),
                    d.intValue("stacksPerPlayer", 1, 27), d.intValue("everySeconds", 5, 600));
                d.end();
                final Json.Fields c = p.object("churn");
                churn = new Churn(c.intValue("apartSeconds", 10, 600), c.intValue("bridgeSeconds", 10, 600),
                    List.copyOf(c.integers("bridgeOffsetsChunks", 1, 16, 1, 255)));
                c.integer("minMerges", 1, Integer.MAX_VALUE);
                c.integer("minSplits", 1, Integer.MAX_VALUE);
                c.end();
            }
        }
        p.end();

        final List<Step> steps = new ArrayList<>();
        for (final Json.Fields s : root.objects("steps", id.equals("S1b") ? 2 : 1, id.equals("S8") ? 1 : 64)) {
            switch (id) {
                case "S1b" -> {
                    s.string("direction", "approach|retreat");
                    steps.add(new Step(s.intValue("separationChunks", 1, 256), fixedCount));
                }
                case "S2" -> steps.add(new Step(separation, s.intValue("entityCount", 1, 100000)));
                case "S3" -> steps.add(new Step(s.intValue("separationChunks", 10, 256), fixedCount));
                default -> steps.add(new Step(separation, fixedCount));
            }
            s.end();
        }
        root.end();

        final Scenario out = new Scenario(id, version, seed, view, simulation, groups, creative, movement, time, difficulty,
            offset, separation, mobs, tolerance, rigs, drop, churn, List.copyOf(steps));
        out.checkRules();
        return out;
    }

    /** 跨欄位規則，只檢查會影響布置的部分。 */
    private void checkRules() {
        if (this.mobs.mix().stream().mapToInt(MixEntry::weightPct).sum() != 100) {
            throw new IllegalArgumentException("entityMix 的 weightPct 加總必須是 100");
        }
        if (this.mobs.mix().stream().map(MixEntry::type).distinct().count() != this.mobs.mix().size()) {
            throw new IllegalArgumentException("entityMix 的 type 不可重複");
        }
        if ((this.mobs.spreadChunks() - 1) / 2 > this.simulationDistance) {
            throw new IllegalArgumentException("spreadChunks 超出模擬距離");
        }
        if (this.rigs != null && this.rigs.towardOtherChunks() > this.simulationDistance - 1) {
            throw new IllegalArgumentException("rigs.towardOtherChunks 必須 ≤ 模擬距離 − 1");
        }
        if (this.churn != null) {
            final List<Integer> offsets = this.churn.bridgeOffsetsChunks();
            if (offsets.size() != this.groups.get(2).players() || new HashSet<>(offsets).size() != offsets.size()) {
                throw new IllegalArgumentException("bridgeOffsetsChunks 不可重複，數量必須等於 shuttle 人數");
            }
            if (offsets.stream().anyMatch(o -> o >= this.separationChunks)) {
                throw new IllegalArgumentException("bridgeOffsetsChunks 必須小於 separationChunks");
            }
            if (this.rigs.hopperItem().equals(this.drop.item())) {
                throw new IllegalArgumentException("hopperItem 與 itemDrop.item 必須不同");
            }
        }
    }

    private static List<Group> groups(final Json.Fields params, final List<String> names) {
        final List<Json.Fields> raw = params.objects("groups", names.size(), names.size());
        final List<Group> out = new ArrayList<>();
        for (int i = 0; i < raw.size(); ++i) {
            out.add(new Group(raw.get(i).string("name", names.get(i)), raw.get(i).intValue("players", 1, 16)));
            raw.get(i).end();
        }
        return List.copyOf(out);
    }

    private static Movement movement(final Json.Fields f) {
        final int side;
        if (f.string("mode", "stand|square").equals("square")) {
            side = f.intValue("sideBlocks", 2, 256);
            f.number("blocksPerTick", Double.MIN_VALUE, 0.28);
        } else {
            side = 0;
        }
        f.end();
        return new Movement(side);
    }

    private static List<MixEntry> mix(final Json.Fields parent) {
        final List<MixEntry> out = new ArrayList<>();
        for (final Json.Fields f : parent.objects("entityMix", 1, 8)) {
            out.add(new MixEntry(f.string("type", MC_ID), f.intValue("weightPct", 1, 100)));
            f.end();
        }
        return List.copyOf(out);
    }

    private static Mobs mobLoad(final Json.Fields f) {
        final List<MixEntry> mix = mix(f);
        final int spread = f.intValue("spreadChunks", 1, 11);
        if (spread % 2 == 0) {
            throw new IllegalArgumentException("spreadChunks 必須是奇數");
        }
        final Mobs out = new Mobs(mix, spread, f.intValue("villagersPerPoiSet", 0, 64), f.intValue("maxEntityCramming", 0, 1000), true);
        f.end();
        return out;
    }

    private static Rigs rigs(final Json.Fields f) {
        final Rigs out = new Rigs(
            f.intValue("clocksPerSite", 1, 16), f.intValue("clockPeriodTicks", 8, 200),
            f.intValue("hoppersPerSite", 1, 16), f.intValue("hopperPeriodTicks", 8, 8),
            f.string("hopperItem", MC_ID), f.intValue("hopperItemsPerRig", 16, 576),
            f.intValue("towardOtherChunks", 0, 8), f.intValue("offsetYBlocks", 4, 64));
        f.end();
        if (out.clockPeriodTicks() % 2 != 0) {
            throw new IllegalArgumentException("clockPeriodTicks 必須是偶數");
        }
        return out;
    }

    private static void timing(final Json.Fields f) {
        for (final Map.Entry<String, Json.Fields> e : Map.of("warmup", f.object("warmup"), "settle", f.object("settle")).entrySet()) {
            e.getValue().intValue("minSeconds", 0, 3600);
            e.getValue().intValue("maxSeconds", 1, 3600);
            e.getValue().intValue("windowSeconds", 5, 60);
            e.getValue().end();
        }
        if (f.intValue("measureSeconds", 5, 14400) % 5 != 0) {
            throw new IllegalArgumentException("measureSeconds 必須是 5 的倍數");
        }
        f.integer("bucketSeconds", 5, 5);
        f.end();
    }
}
