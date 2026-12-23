package io.github.apple050620312.lightcone.benchmark.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScenarioTest {

    @Test
    void readsDefaults() {
        final Scenario s3 = Fixtures.scenario("S3", 1);
        assertEquals(5, s3.offsetChunks());
        assertEquals(12, s3.totalPlayers());
        assertEquals(9, s3.steps().size());
        assertEquals(new Scenario.Step(128, 10000), s3.steps().getFirst());
        final Scenario s8 = Fixtures.scenario("S8", 0);
        assertEquals(new Scenario.Step(128, 100), s8.steps().getFirst());
        assertEquals(new Scenario.ItemDrop("minecraft:gold_ingot", 64, 8, 10), s8.drop());
        assertEquals(new Scenario.Step(128, 25000), Fixtures.scenario("S2", 0).steps().getLast());
        assertEquals(21, Fixtures.scenario("S1b", 2).steps().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"S1b", "S2", "S3", "S8"})
    void rejectsContractInvalidExamples(final String id) throws IOException {
        try (Stream<Path> files = Files.list(Fixtures.CONTRACT.resolve("examples/scenario-" + id))) {
            for (final Path file : files.filter(f -> f.getFileName().toString().startsWith("invalid-")).toList()) {
                final JsonObject json = Fixtures.read(file);
                json.add("variants", Json.parseObject("{\"v\":[{}]}").get("v"));
                assertThrows(IllegalArgumentException.class, () -> Scenario.parse(json.toString()), file.toString());
            }
        }
    }

    @Test
    void rejectsBrokenRules() {
        rejects("S3", p -> p.addProperty("extra", 1));
        rejects("S3", p -> p.addProperty("offsetChunks", 1.5));
        rejects("S3", p -> p.addProperty("offsetChunks", "1"));
        rejects("S3", p -> p.getAsJsonObject("rigs").addProperty("towardOtherChunks", 4));
        rejects("S3", p -> p.getAsJsonObject("rigs").addProperty("clockPeriodTicks", 21));
        rejects("S2", p -> p.getAsJsonObject("mobLoad").addProperty("spreadChunks", 11));
        rejects("S2", p -> p.getAsJsonObject("mobLoad").getAsJsonArray("entityMix").remove(0));
        rejects("S8", p -> p.getAsJsonObject("churn").getAsJsonArray("bridgeOffsetsChunks").remove(0));
        rejects("S8", p -> p.getAsJsonObject("itemDrop").addProperty("item", "minecraft:iron_ingot"));
        final JsonObject unresolved = Fixtures.read(Fixtures.CONTRACT.resolve("scenarios/S3.default.json"));
        assertThrows(IllegalArgumentException.class, () -> Scenario.parse(unresolved.toString()));
    }

    @Test
    void setupProblemsAreScenarioMismatch(@TempDir final Path dir) throws IOException {
        assertEquals(ErrorCode.SCENARIO_MISMATCH, assertThrows(BenchException.class, () -> RunSetup.load(null, "001_A_x")).code());
        final BenchException missing = assertThrows(BenchException.class, () -> RunSetup.load(dir.toString(), "001_A_x"));
        assertEquals(ErrorCode.SCENARIO_MISMATCH, missing.code());
        assertTrue(!missing.getMessage().contains(dir.toString()), "訊息不可以帶本機路徑");
        Files.writeString(dir.resolve("scenario.json"), "{\"id\":");
        assertEquals(ErrorCode.SCENARIO_MISMATCH, assertThrows(BenchException.class, () -> RunSetup.load(dir.toString(), "001_A_x")).code());
    }

    private static void rejects(final String id, final Consumer<JsonObject> change) {
        final JsonObject json = Fixtures.resolved(id, 0);
        change.accept(Fixtures.params(json));
        assertThrows(IllegalArgumentException.class, () -> Scenario.parse(json.toString()));
    }
}
