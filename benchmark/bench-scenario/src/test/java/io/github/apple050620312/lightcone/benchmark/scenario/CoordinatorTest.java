package io.github.apple050620312.lightcone.benchmark.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class CoordinatorTest {

    private static final String RUN_ID = "001_A_check";

    /** 一次測試的 runner 端：送指令、等回覆，並留下完整的往來紀錄。 */
    private static final class Session implements AutoCloseable {

        final RunClock clock;
        final FakeServer server;
        final Coordinator coordinator;
        final BlockingQueue<JsonObject> events = new LinkedBlockingQueue<>();
        final List<JsonObject> control = new ArrayList<>();
        final Path dir;
        final JsonObject scenario;
        int seq;

        Session(final JsonObject scenario, final Path dir, final String kind, final double speed) throws IOException {
            this.scenario = scenario;
            this.dir = dir;
            Files.createDirectories(dir);
            for (final String old : List.of("rigs.ndjson", "manifest.json")) {
                Files.deleteIfExists(dir.resolve(old));
            }
            Files.writeString(dir.resolve("scenario.json"), scenario + "\n");
            this.clock = new RunClock(System::nanoTime, 40_000, speed);
            this.server = new FakeServer(this.clock, kind);
            this.coordinator = new Coordinator(this.clock, json -> {
                assertTrue(json.length() < 8000 && json.chars().allMatch(c -> c >= 32 && c < 127), json);
                final JsonObject event = Json.parseObject(json);
                this.record("evt", event);
                this.events.add(event);
            }, (message, cause) -> { });
        }

        Session start() throws InterruptedException {
            this.coordinator.ready(RunSetup.load(this.dir.toString(), RUN_ID).flows(this.server, this.clock), "0.1.0");
            this.expect("ready");
            return this;
        }

        private synchronized void record(final String direction, final JsonObject msg) {
            final JsonObject line = new JsonObject();
            line.addProperty("t", this.clock.now());
            line.addProperty("ch", "scenario");
            line.addProperty("dir", direction);
            line.add("msg", msg);
            this.control.add(line);
        }

        void send(final String cmd, final String fields) {
            final String json = "{\"seq\":" + ++this.seq + ",\"cmd\":\"" + cmd + "\"" + (fields.isEmpty() ? "" : "," + fields) + "}";
            this.record("cmd", Json.parseObject(json));
            this.coordinator.submit(new String[] {json});
        }

        JsonObject expect(final String event) throws InterruptedException {
            while (true) {
                final JsonObject next = this.events.poll(30, TimeUnit.SECONDS);
                assertNotNull(next, "等不到 " + event);
                if (!next.get("event").getAsString().equals("progress")) {
                    assertEquals(event, next.get("event").getAsString(), next.toString());
                    return next;
                }
            }
        }

        JsonObject call(final String cmd, final String fields, final String event) throws InterruptedException {
            this.send(cmd, fields);
            final JsonObject reply = this.expect(event);
            assertEquals(this.seq, reply.get("seq").getAsInt());
            return reply;
        }

        JsonObject error(final String cmd, final String fields, final String code, final boolean recoverable) throws InterruptedException {
            final JsonObject reply = this.call(cmd, fields, "error");
            assertEquals(code, reply.get("code").getAsString(), reply.toString());
            assertEquals(recoverable, reply.get("recoverable").getAsBoolean());
            return reply;
        }

        /** 還原已經布置好的世界，再執行 prepare。 */
        void prepared() throws InterruptedException {
            final ScenarioPlan plan = new ScenarioPlan(Scenario.parse(this.scenario.toString()));
            this.server.blocks.putAll(ScenarioPlanTest.blocks(plan));
            this.server.join(plan.scenario().totalPlayers());
            this.call("prepare", "\"structureSha256\":\"" + plan.expectedSha256() + "\"", "prepared");
        }

        JsonObject measure(final int step) throws InterruptedException {
            final int buckets = this.scenario.getAsJsonObject("timing").get("measureSeconds").getAsInt() / 5;
            this.call("measure", "\"step\":" + step + ",\"measureStartT\":" + (this.clock.now() + 15000) + ",\"buckets\":" + buckets + ",\"bucketMs\":5000", "measuring");
            return this.expect("measured");
        }

        @Override
        public void close() {
            this.coordinator.close();
            this.server.close();
        }
    }

    private static JsonObject small(final String id) {
        final JsonObject json = Fixtures.resolved(id, 0);
        json.getAsJsonObject("timing").addProperty("measureSeconds", id.equals("S8") ? 120 : 10);
        final JsonObject params = Fixtures.params(json);
        if (id.equals("S3")) {
            params.addProperty("machineEntityCount", 500);
        } else if (id.equals("S8")) {
            params.getAsJsonObject("churn").addProperty("apartSeconds", 20);
            params.getAsJsonObject("churn").addProperty("bridgeSeconds", 10);
        }
        return json;
    }

    private static Path output(final String name) {
        return Path.of(System.getProperty("bench.checkDir"), name);
    }

    @Test
    void transitionsMatchTheContract() {
        final JsonObject spec = Fixtures.read(Fixtures.CONTRACT.resolve("protocol/state-machine.json"))
            .getAsJsonObject("components").getAsJsonObject("scenario");
        final TreeSet<String> ended = strings(spec.getAsJsonArray("ended"));
        final JsonObject commands = spec.getAsJsonObject("commands");
        assertEquals(Command.Type.values().length, commands.size());
        for (final Command.Type type : Command.Type.values()) {
            final JsonObject c = commands.getAsJsonObject(type.name().toLowerCase());
            assertEquals(c.get("during").getAsString(), type.during.name());
            assertEquals(c.get("success").getAsString(), type.success);
            assertEquals(c.get("to").getAsString(), type.to.name());
            assertTrue(type.seconds < c.get("timeoutSeconds").getAsInt());
            final TreeSet<String> from = type.from.stream().map(Enum::name).collect(Collectors.toCollection(TreeSet::new));
            if (type == Command.Type.ABORT) {
                assertFalse(from.stream().anyMatch(ended::contains));
                assertTrue(from.contains("FAILED") && from.contains("MEASURING") && !from.contains("BOOT"));
            } else {
                assertEquals(strings(c.getAsJsonArray("from")), from);
            }
        }
    }

    @Test
    void buildThenPrepareGiveTheSameHash(@TempDir final Path dir) throws Exception {
        final String sha;
        final Map<BlockPos, String> world;
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            sha = s.call("build", "", "built").get("structureSha256").getAsString();
            assertEquals(new ScenarioPlan(Fixtures.scenario("S3", 0)).chunks().size(), s.server.actions.stream().filter("place"::equals).count());
            world = Map.copyOf(s.server.blocks);
            s.error("prepare", "\"structureSha256\":\"" + sha + "\"", "bad_state", true);
        }
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.server.blocks.putAll(world);
            assertEquals(sha, s.call("prepare", "\"structureSha256\":\"" + sha + "\"", "prepared").get("structureSha256").getAsString());
        }
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.server.blocks.putAll(world);
            s.error("prepare", "\"structureSha256\":\"" + "0".repeat(64) + "\"", "structure_mismatch", false);
            s.error("finish", "", "bad_state", true);
            s.call("abort", "", "aborted");
        }
    }

    @Test
    void neighborRunWritesRigsForEveryStep() throws Exception {
        try (Session s = new Session(small("S3"), output("S3"), "folia", 40).start()) {
            s.prepared();
            for (int step = 0; step < 2; ++step) {
                final JsonObject ready = s.call("step", "\"step\":" + step + ",\"scenarioStep\":" + (step == 0 ? 3 : 8), "step_ready");
                assertEquals(500, ready.get("entities").getAsInt());
                assertEquals(12, ready.get("players").getAsInt());
                s.clock.sleepUntil(s.clock.now() + 8000);
                final JsonObject checked = s.call("check", "\"step\":" + step, "checked");
                assertTrue(checked.get("pass").getAsBoolean(), checked.toString());
                assertEquals(List.of("structure_hash", "player_count", "positions", "entity_count", "rigs_running"), names(checked));
                final JsonObject measured = s.measure(step);
                assertTrue(measured.get("pass").getAsBoolean());
                assertEquals(32, measured.getAsJsonObject("lines").get("rigs").getAsInt());
                assertEquals(List.of("player_count", "entity_count"), names(measured));
            }
            s.call("finish", "", "finished");
            // 機器組只傳送一次，鄰居每個 step 都傳送
            assertEquals(1, s.server.actions.stream().filter(a -> a.startsWith("teleport b0000 ")).count());
            assertEquals(List.of("teleport b0004 80", "teleport b0004 10"), s.server.actions.stream().filter(a -> a.startsWith("teleport b0004 ")).toList());
            assertEquals(500, s.server.alive.size());

            final List<String> lines = Files.readAllLines(s.dir.resolve("rigs.ndjson"));
            assertEquals(64, lines.size());
            for (final String line : lines) {
                final JsonObject row = Json.parseObject(line);
                final long ticks = row.get("ticks").getAsLong();
                assertEquals(200, ticks, 1, line);
                assertTrue(Math.abs(row.get("count").getAsLong() * row.get("periodTicks").getAsLong() - ticks) <= row.get("periodTicks").getAsLong(), line);
            }
            writeRunDir(s, 2);
        }
    }

    @Test
    void correctnessRunWritesManifestBeforeStepReady() throws Exception {
        try (Session s = new Session(small("S8"), output("S8"), "folia", 60).start()) {
            s.prepared();
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            final JsonObject manifest = Fixtures.read(s.dir.resolve("manifest.json"));
            final Map<String, Integer> items = manifest.getAsJsonArray("trackedItems").asList().stream().map(JsonElement::getAsJsonObject)
                .collect(Collectors.toMap(i -> i.get("item").getAsString(), i -> i.get("count").getAsInt()));
            assertEquals(Map.of("minecraft:gold_ingot", 3 * 8 * 64, "minecraft:iron_ingot", 2 * 8 * 128), items);
            final TreeSet<String> listed = manifest.getAsJsonArray("trackedEntities").asList().stream()
                .map(e -> e.getAsJsonObject().get("uuid").getAsString()).collect(Collectors.toCollection(TreeSet::new));
            assertEquals(s.server.alive.stream().map(m -> m.uuid().toString()).collect(Collectors.toCollection(TreeSet::new)), listed);
            assertEquals(200, listed.size());

            s.clock.sleepUntil(s.clock.now() + 8000);
            final JsonObject checked = s.call("check", "\"step\":0", "checked");
            assertTrue(checked.get("pass").getAsBoolean(), checked.toString());
            assertTrue(names(checked).contains("groups_separate"));
            s.server.actions.clear();
            assertEquals(List.of("player_count"), names(s.measure(0)));
            final List<String> first = s.server.actions.stream().filter(a -> a.endsWith("b0008") || a.startsWith("teleport b0008 ")).toList();
            assertEquals(List.of("drop b0008", "teleport b0008 32", "drop b0008", "teleport b0008 0", "drop b0008"), first.subList(0, 5));
            assertFalse(s.server.actions.stream().anyMatch(a -> a.contains("b0000")));
            s.call("finish", "", "finished");
            assertTrue(s.server.actions.contains("settle"));
            writeRunDir(s, 1);
        }
    }

    @Test
    void separationRunRespawnsOnlyTheMovedGroup(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S1b"), dir, "paper", 40).start()) {
            s.prepared();
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            final java.util.Set<ServerOps.Mob> before = java.util.Set.copyOf(s.server.alive);
            assertEquals(200, s.call("step", "\"step\":1,\"scenarioStep\":10", "step_ready").get("entities").getAsInt());
            assertEquals(200, s.server.alive.size());
            assertEquals(100, s.server.alive.stream().filter(before::contains).count());
            assertTrue(s.server.actions.indexOf("remove") < s.server.actions.lastIndexOf("teleport b0004 16"));
            assertEquals(List.of("structure_hash", "player_count", "positions"), names(s.call("check", "\"step\":1", "checked")));
            assertEquals(0, s.measure(1).getAsJsonObject("lines").get("rigs").getAsInt());
            assertFalse(Files.exists(dir.resolve("rigs.ndjson")));
        }
    }

    @Test
    void hotspotKeepsExistingMobsAndReportsLosses(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S2"), dir, "paper", 40).start()) {
            s.prepared();
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            final java.util.Set<ServerOps.Mob> before = java.util.Set.copyOf(s.server.alive);
            assertEquals(2000, s.call("step", "\"step\":1,\"scenarioStep\":1", "step_ready").get("entities").getAsInt());
            assertTrue(s.server.alive.containsAll(before));
            final JsonObject region = s.call("check", "\"step\":1", "checked").getAsJsonArray("checks").get(4).getAsJsonObject();
            assertTrue(region.get("name").getAsString().equals("groups_separate") && region.get("pass").isJsonNull());
            s.server.alive.stream().limit(21).toList().forEach(s.server.alive::remove);
            s.server.players.remove("b0007");
            final JsonObject checked = s.call("check", "\"step\":1", "checked");
            assertFalse(checked.get("pass").getAsBoolean());
            for (final int failed : new int[] {1, 2, 3}) {
                assertFalse(checked.getAsJsonArray("checks").get(failed).getAsJsonObject().get("pass").getAsBoolean());
            }
        }
    }

    @Test
    void changedBlocksFailTheCheck(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.prepared();
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            s.server.blocks.put(new BlockPos(20, ChunkPlan.GROUND_Y, 3), "minecraft:dirt[snowy=false]");
            final JsonObject checked = s.call("check", "\"step\":0", "checked");
            assertFalse(checked.getAsJsonArray("checks").get(0).getAsJsonObject().get("pass").getAsBoolean());
        }
    }

    @Test
    void rejectsBadCommandsWithoutSideEffects(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.coordinator.submit(new String[] {"{\"seq\":1,", "\"cmd\":\"build\"}"});
            JsonObject reply = s.expect("error");
            assertEquals("bad_request", reply.get("code").getAsString());
            assertEquals(1, reply.get("seq").getAsInt());
            s.coordinator.submit(new String[] {"not-json"});
            reply = s.expect("error");
            assertEquals(2, reply.get("seq").getAsInt());
            s.seq = 2;
            s.error("build", "\"extra\":1", "bad_request", true);
            s.error("jump", "", "bad_request", true);
            s.error("check", "\"step\":0", "bad_state", true);
            s.prepared();
            s.error("step", "\"step\":0,\"scenarioStep\":99", "scenario_mismatch", true);
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            s.error("check", "\"step\":1", "scenario_mismatch", true);
            s.call("check", "\"step\":0", "checked");
            s.error("measure", "\"step\":0,\"measureStartT\":" + (s.clock.now() + 300) + ",\"buckets\":1,\"bucketMs\":5000", "start_in_past", true);
            s.call("check", "\"step\":0", "checked");
        }
    }

    @Test
    void abortInterruptsAHangingServer(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.prepared();
            s.server.hanging.add("teleport");
            s.send("step", "\"step\":0,\"scenarioStep\":0");
            s.error("check", "\"step\":0", "busy", true);
            s.send("abort", "");
            final JsonObject interrupted = s.expect("error");
            assertEquals("aborted", interrupted.get("code").getAsString());
            assertEquals(s.seq - 2, interrupted.get("seq").getAsInt());
            assertEquals(s.seq, s.expect("aborted").get("seq").getAsInt());
            assertTrue(s.server.cancelled);
            s.error("abort", "", "bad_state", true);
        }
    }

    @Test
    void failuresAndTimeoutsAreReported(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.prepared();
            s.server.failing.add("spawn");
            assertTrue(s.error("step", "\"step\":0,\"scenarioStep\":0", "internal", false).get("message").getAsString().contains("故意失敗"));
        }
        try (Session s = new Session(small("S3"), dir, "folia", 1000).start()) {
            s.server.hanging.add("rules");
            s.error("prepare", "\"structureSha256\":\"" + "0".repeat(64) + "\"", "timeout", false);
        }
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.prepared();
            s.server.players.remove("b0011");
            s.error("step", "\"step\":0,\"scenarioStep\":0", "teleport_failed", false);
        }
        try (Session s = new Session(small("S3"), dir, "folia", 1).start()) {
            s.prepared();
            s.server.hanging.add("teleport");
            s.send("step", "\"step\":0,\"scenarioStep\":0");
            s.coordinator.fatal(ErrorCode.INTERNAL, "計數失敗", null);
            assertEquals("internal", s.expect("error").get("code").getAsString());
            assertEquals("internal", s.expect("fatal").get("code").getAsString());
            s.call("abort", "", "aborted");
        }
    }

    @Test
    void frozenRegionStillWritesRigs(@TempDir final Path dir) throws Exception {
        try (Session s = new Session(small("S3"), dir, "folia", 40).start()) {
            s.prepared();
            s.call("step", "\"step\":0,\"scenarioStep\":0", "step_ready");
            s.call("check", "\"step\":0", "checked");
            s.server.ticking = false;
            assertEquals(32, s.measure(0).getAsJsonObject("lines").get("rigs").getAsInt());
            for (final String line : Files.readAllLines(dir.resolve("rigs.ndjson"))) {
                assertEquals(0, Json.parseObject(line).get("ticks").getAsInt());
            }
        }
    }

    private static TreeSet<String> strings(final JsonArray array) {
        return array.asList().stream().map(JsonElement::getAsString).collect(Collectors.toCollection(TreeSet::new));
    }

    private static List<String> names(final JsonObject event) {
        return event.getAsJsonArray("checks").asList().stream().map(c -> c.getAsJsonObject().get("name").getAsString()).toList();
    }

    /** 補上其他元件的檔案，讓契約的 {@code validate.py --run-dir} 能檢查這個外掛的輸出。 */
    private static void writeRunDir(final Session s, final int steps) throws IOException {
        final JsonObject run = Fixtures.read(Fixtures.CONTRACT.resolve("examples/run-dir/run.json"));
        run.addProperty("runId", RUN_ID);
        final JsonObject scenario = run.getAsJsonObject("scenario");
        scenario.add("id", s.scenario.get("id"));
        scenario.add("params", s.scenario.get("params"));
        final JsonArray groups = new JsonArray();
        int first = 0;
        for (final JsonElement raw : Fixtures.params(s.scenario).getAsJsonArray("groups")) {
            final JsonObject group = new JsonObject();
            group.add("name", raw.getAsJsonObject().get("name"));
            group.addProperty("firstBot", first);
            group.add("count", raw.getAsJsonObject().get("players"));
            first += raw.getAsJsonObject().get("players").getAsInt();
            groups.add(group);
        }
        run.getAsJsonObject("load").add("groups", groups);
        run.getAsJsonObject("load").addProperty("bots", first);
        final int seconds = s.scenario.getAsJsonObject("timing").get("measureSeconds").getAsInt();
        run.getAsJsonObject("timing").addProperty("measureSeconds", seconds);
        final JsonObject template = run.getAsJsonArray("steps").get(0).getAsJsonObject();
        final List<JsonObject> commands = s.control.stream().filter(l -> l.get("dir").getAsString().equals("cmd")).map(l -> l.getAsJsonObject("msg")).toList();
        final JsonArray rows = new JsonArray();
        for (int i = 0; i < steps; ++i) {
            final int step = i;
            final JsonObject row = template.deepCopy();
            row.addProperty("step", step);
            final long start = commands.stream().filter(c -> c.get("cmd").getAsString().equals("measure") && c.get("step").getAsInt() == step)
                .findFirst().orElseThrow().get("measureStartT").getAsLong();
            final JsonObject ran = commands.stream().filter(c -> c.get("cmd").getAsString().equals("step") && c.get("step").getAsInt() == step).findFirst().orElseThrow();
            row.add("params", s.scenario.getAsJsonArray("steps").get(ran.get("scenarioStep").getAsInt()));
            row.addProperty("measureStartT", start);
            row.addProperty("measureEndT", start + seconds * 1000L);
            for (final String[] pair : new String[][] {{"checked", "precheck"}, {"measured", "postcheck"}}) {
                s.control.stream().map(l -> l.getAsJsonObject("msg")).filter(m -> m.has("event") && m.get("event").getAsString().equals(pair[0]) && m.get("step").getAsInt() == step)
                    .forEach(m -> row.add(pair[1], m.get("checks")));
            }
            rows.add(row);
        }
        run.add("steps", rows);
        // 這裡只有本外掛的輸出，不能宣稱是有效的 run
        run.getAsJsonObject("validity").addProperty("status", "invalid");
        run.getAsJsonObject("validity").add("reasons", Json.parseObject("{\"r\":[\"harness_error\"]}").get("r"));
        Files.writeString(s.dir.resolve("run.json"), run + "\n");

        final StringBuilder control = new StringBuilder();
        for (final JsonObject line : s.control) {
            control.append(Json.ascii(line)).append('\n');
        }
        final long t = s.clock.now();
        for (final String other : List.of(
            "\"ch\":\"metrics\",\"dir\":\"evt\",\"msg\":{\"src\":\"metrics\",\"event\":\"ready\",\"t\":T,\"pluginVersion\":\"0\",\"regionSource\":\"folia\",\"worlds\":[\"minecraft:overworld\"]}",
            "\"ch\":\"metrics\",\"dir\":\"cmd\",\"msg\":{\"seq\":1,\"cmd\":\"close\"}",
            "\"ch\":\"metrics\",\"dir\":\"evt\",\"msg\":{\"src\":\"metrics\",\"event\":\"closed\",\"t\":T,\"seq\":1}",
            "\"ch\":\"loadgen\",\"dir\":\"evt\",\"msg\":{\"src\":\"loadgen\",\"event\":\"ready\",\"t\":T,\"version\":\"0\",\"protocol\":777}",
            "\"ch\":\"loadgen\",\"dir\":\"cmd\",\"msg\":{\"seq\":1,\"cmd\":\"quit\"}",
            "\"ch\":\"loadgen\",\"dir\":\"evt\",\"msg\":{\"src\":\"loadgen\",\"event\":\"bye\",\"t\":T,\"seq\":1}")) {
            control.append("{\"t\":").append(t).append(',').append(other.replace("T,", t + ",")).append("}\n");
        }
        Files.writeString(s.dir.resolve("control.ndjson"), control);
    }
}
