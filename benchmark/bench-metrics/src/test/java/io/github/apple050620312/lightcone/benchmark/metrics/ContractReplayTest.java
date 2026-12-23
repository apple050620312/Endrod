package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 把契約裡的資料還原成一連串 tick，經過完整的控制協定重新量一次，結果必須和原本的資料相同。
 *
 * <p>MSPT 欄位除外：契約案例為了方便手算只放少數樣本，實際上每個 tick 都有一個。
 * 結果另外寫到 {@code build/contract-check}，由 {@code tools/check_contract.py} 用契約的程式檢查。</p>
 */
class ContractReplayTest {

    private static final Path OUTPUT = Path.of(System.getProperty("bench.replayDir"));
    private static final long BUCKET = 5_000_000_000L;
    private static final String[] COMPARED =
        {"ticks", "regionId", "regionChanges", "x", "z", "players", "entities", "chunks", "isNew", "isGone"};

    static List<Path> directories() throws IOException {
        try (Stream<Path> cases = Files.list(FormatTest.CONTRACT.resolve("metrics-cases"))) {
            return Stream.concat(cases.filter(Files::isDirectory).sorted(),
                Stream.of(FormatTest.CONTRACT.resolve("examples/run-dir"))).toList();
        }
    }

    @ParameterizedTest
    @MethodSource("directories")
    void replay(final Path source) throws IOException {
        final Path output = OUTPUT.resolve(source.getFileName().toString());
        Files.createDirectories(output);
        final List<JsonObject> players = load(source.resolve("players.ndjson"));
        final List<JsonObject> regions = load(source.resolve("regions.ndjson"));
        final StringBuilder allPlayers = new StringBuilder();
        final StringBuilder allRegions = new StringBuilder();
        for (final int step : new TreeSet<>(regions.stream().map(row -> row.get("step").getAsInt()).toList())) {
            final Path directory = output.resolve("step-" + step);
            Files.createDirectories(directory);
            for (final String name : List.of("players.ndjson", "regions.ndjson")) {
                Files.deleteIfExists(directory.resolve(name));
            }
            final Replay replay = new Replay(directory, step, ofStep(players, step), ofStep(regions, step));
            replay.run();
            allPlayers.append(compare(replay.players, load(directory.resolve("players.ndjson")), "player", Set.of()));
            allRegions.append(compare(replay.regions, load(directory.resolve("regions.ndjson")), "regionId",
                replay.vanishedBetweenBuckets));
            Files.writeString(output.resolve("events-" + step + ".ndjson"),
                replay.rig.events.stream().map(event -> event + "\n").collect(Collectors.joining()));
        }
        Files.writeString(output.resolve("players.ndjson"), allPlayers);
        Files.writeString(output.resolve("regions.ndjson"), allRegions);
    }

    /** 案例裡的 region 可以剛好在兩格之間消失。真正量測時下一格會多一行 0 秒的 {@code isGone}，比對時略過。 */
    private static String compare(final List<JsonObject> expected, final List<JsonObject> actual, final String key,
                                  final Set<String> vanished) {
        final Map<String, JsonObject> rows = new HashMap<>();
        final StringBuilder kept = new StringBuilder();
        for (final JsonObject row : actual) {
            final String id = id(row, key);
            if (vanished.contains(id)) {
                assertEquals(0.0, row.get("seconds").getAsDouble(), id);
                assertTrue(row.get("isGone").getAsBoolean(), id);
                continue;
            }
            rows.put(id, row);
            kept.append(row).append('\n');
        }
        for (final JsonObject row : expected) {
            final String id = id(row, key);
            final JsonObject found = rows.remove(id);
            assertNotNull(found, "少了 " + id);
            for (final String field : COMPARED) {
                assertEquals(row.get(field), found.get(field), id + " " + field);
            }
            assertEquals(row.get("seconds").getAsDouble(), found.get("seconds").getAsDouble(), 1.0E-6, id);
            assertEquals(row.get("t").getAsDouble(), found.get("t").getAsDouble(), 20.0, id);
        }
        assertEquals(Map.of(), rows, "多出來的資料");
        return kept.toString();
    }

    private static String id(final JsonObject row, final String key) {
        return row.get("bucket").getAsInt() + "/" + row.get(key).getAsString();
    }

    private static List<JsonObject> load(final Path file) throws IOException {
        return Files.readAllLines(file).stream().map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
    }

    private static List<JsonObject> ofStep(final List<JsonObject> rows, final int step) {
        return rows.stream().filter(row -> row.get("step").getAsInt() == step).toList();
    }

    /** 重播一個 step。 */
    private static final class Replay {

        private final EngineRig rig;
        private final Path directory;
        private final int step;
        private final int buckets;
        private final long startMs;
        private final List<JsonObject> players;
        private final List<JsonObject> regions;
        private final Set<String> vanishedBetweenBuckets = new TreeSet<>();
        /** 同一時間點先執行 before，取樣，再執行 after。 */
        private final TreeMap<Long, List<Runnable>> before = new TreeMap<>();
        private final TreeMap<Long, List<Runnable>> after = new TreeMap<>();

        Replay(final Path directory, final int step, final List<JsonObject> players, final List<JsonObject> regions) {
            this.directory = directory;
            this.step = step;
            this.players = players;
            this.regions = regions;
            this.buckets = regions.stream().mapToInt(row -> row.get("bucket").getAsInt()).max().orElseThrow() + 1;
            final long firstEnd = regions.stream().filter(row -> row.get("bucket").getAsInt() == 0)
                .mapToLong(row -> row.get("t").getAsLong()).min().orElseThrow();
            this.startMs = firstEnd / 1000L * 1000L - 5000L;
            this.rig = new EngineRig(directory, new TickLog());
        }

        private static void at(final TreeMap<Long, List<Runnable>> events, final long nanos, final Runnable task) {
            events.computeIfAbsent(nanos, ignored -> new ArrayList<>()).add(task);
        }

        private long startOf(final int bucket) {
            return VirtualTime.ORIGIN + this.startMs * 1_000_000L + bucket * BUCKET;
        }

        void run() throws IOException {
            EngineRig.scenario(this.directory, this.step + 1, this.buckets);
            this.regions.forEach(this::planRegion);
            final Map<String, List<JsonObject>> byPlayer = new TreeMap<>();
            this.players.forEach(row ->
                byPlayer.computeIfAbsent(row.get("player").getAsString(), ignored -> new ArrayList<>()).add(row));
            byPlayer.forEach(this::planPlayer);

            this.rig.time.setMillis(this.startMs - 20_000L);
            this.rig.ready();
            this.rig.command("{\"seq\":1,\"cmd\":\"watch\",\"step\":" + this.step + ",\"windowSeconds\":5}");
            this.advanceTo(this.startOf(0) - 8_000_000_000L);
            this.rig.command("{\"seq\":2,\"cmd\":\"measure\",\"step\":" + this.step + ",\"measureStartT\":" + this.startMs
                + ",\"buckets\":" + this.buckets + ",\"bucketMs\":5000}");
            this.advanceTo(this.startOf(this.buckets) + 100_000_000L);
            final JsonObject measured = this.rig.await("measured");
            assertEquals(this.regions.size() + this.vanishedBetweenBuckets.size(),
                measured.getAsJsonObject("lines").get("regions").getAsInt());
            assertEquals(this.players.size(), measured.getAsJsonObject("lines").get("players").getAsInt());
            this.rig.command("{\"seq\":3,\"cmd\":\"close\"}");
            this.rig.await("closed");
            assertEquals(List.of(), this.rig.warnings);
        }

        private void advanceTo(final long target) {
            while (true) {
                long next = Math.max(this.rig.engine.advance(), this.rig.time.getAsLong());
                for (final TreeMap<Long, List<Runnable>> events : List.of(this.before, this.after)) {
                    next = events.isEmpty() ? next : Math.min(next, events.firstKey());
                }
                if (next > target) {
                    this.rig.time.setNanos(target);
                    return;
                }
                this.rig.time.setNanos(next);
                runDue(this.before, next);
                this.rig.engine.advance();
                runDue(this.after, next);
            }
        }

        private static void runDue(final TreeMap<Long, List<Runnable>> events, final long now) {
            while (!events.isEmpty() && events.firstKey() <= now) {
                events.pollFirstEntry().getValue().forEach(Runnable::run);
            }
        }

        private static long key(final JsonObject row) {
            final String[] parts = row.get("regionId").getAsString().substring(1).split(":");
            return RegionKeys.of(Integer.parseInt(parts[0]), Long.parseLong(parts[1]));
        }

        private static long nanos(final JsonObject row) {
            return Math.round(row.get("seconds").getAsDouble() * 1.0E9);
        }

        private void planRegion(final JsonObject row) {
            final int bucket = row.get("bucket").getAsInt();
            final long key = key(row);
            final boolean isNew = row.get("isNew").getAsBoolean();
            final long from = isNew ? this.startOf(bucket + 1) - nanos(row) : this.startOf(bucket);
            final long to = from + nanos(row);
            final Runnable update = () -> {
                final FakeRegions.Region region = this.rig.regions.add(key);
                region.players = row.get("players").getAsInt();
                region.entities = row.get("entities").getAsInt();
                region.chunks = row.get("chunks").getAsInt();
            };
            if (isNew) {
                at(this.before, from, update);
            } else if (bucket == 0) {
                update.run();
            } else {
                at(this.after, from, update);
            }
            final boolean continues = this.regions.stream().anyMatch(other ->
                other.get("bucket").getAsInt() == bucket + 1 && key(other) == key);
            if (!continues) {
                at(this.after, to, () -> this.rig.regions.regions.remove(key));
                if (!row.get("isGone").getAsBoolean() && bucket + 1 < this.buckets) {
                    this.vanishedBetweenBuckets.add((bucket + 1) + "/" + row.get("regionId").getAsString());
                }
            }
            final JsonArray samples = row.getAsJsonArray("msptSamples");
            final int ticks = row.get("ticks").getAsInt();
            for (int i = 1; i <= ticks; ++i) {
                final long duration =
                    samples.isEmpty() ? 1_000_000L : Math.round(samples.get(i % samples.size()).getAsDouble() * 1.0E6);
                at(this.before, from + (to - from) * i / ticks, () -> {
                    ++this.rig.regions.add(key).tick;
                    this.rig.log.record(key, this.rig.time.getAsLong(), duration);
                });
            }
        }

        private void planPlayer(final String name, final List<JsonObject> rows) {
            final PlayerCounter counter = new PlayerCounter(name, this.rig.time);
            this.rig.registry.add(counter);
            final JsonObject first = rows.getFirst();
            assertEquals(0, first.get("bucket").getAsInt(), "契約案例的玩家都從第一格開始");
            // 量測前的最後一個 tick。第一格就換過 region 的話，先放在別的 region
            final long origin = first.get("regionChanges").getAsInt() == 0 ? key(first) : RegionKeys.of(0, 999L);
            at(this.before, this.startOf(0) - 1L, () -> counter.onTick(origin, x(first), z(first)));
            for (final JsonObject row : rows) {
                final long from = this.startOf(row.get("bucket").getAsInt());
                final int ticks = row.get("ticks").getAsInt();
                for (int i = 1; i <= ticks; ++i) {
                    at(this.before, from + nanos(row) * i / ticks, () -> counter.onTick(key(row), x(row), z(row)));
                }
            }
            final JsonObject last = rows.getLast();
            at(this.before, this.startOf(last.get("bucket").getAsInt()) + nanos(last), counter::onLeave);
        }

        private static double x(final JsonObject row) {
            return row.get("x").getAsDouble() + 0.25;
        }

        private static double z(final JsonObject row) {
            return row.get("z").getAsDouble() + 0.75;
        }
    }
}
