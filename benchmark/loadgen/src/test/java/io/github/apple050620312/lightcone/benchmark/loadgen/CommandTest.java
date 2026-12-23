package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CommandTest {
    @Test
    void agreesWithContractExamples() throws Exception {
        List<Path> files;
        try (var list = Files.list(Path.of("../contract/examples/loadgen-command"))) {
            files = list.toList();
        }
        assertTrue(files.size() >= 7);
        for (Path file : files) {
            String text = Files.readString(file);
            if (file.getFileName().toString().startsWith("valid-")) {
                Command.parse(text);
            } else {
                assertThrows(Command.BadRequest.class, () -> Command.parse(text), file.toString());
            }
        }
    }

    @Test
    void readsFields() throws Exception {
        assertEquals(new Command.Join(1, 100, 50, 7),
            Command.parse("{\"seq\":1,\"cmd\":\"join\",\"count\":1e2,\"intervalMs\":50.0,\"viewDistance\":7}"));
        assertEquals(new Command.Path(2, new Movement(16, 0.2)), Command.parse(
            "{\"seq\":2,\"cmd\":\"path\",\"movement\":{\"mode\":\"square\",\"sideBlocks\":16,\"blocksPerTick\":0.2}}"));
    }

    /** 編號讀得到時要能回覆，讀不到時以 0 表示。 */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', value = {
        "0 | not json", "0 | []", "0 | {}", "0 | {\"cmd\":\"quit\"}", "0 | {\"seq\":0,\"cmd\":\"quit\"}",
        "0 | {\"seq\":1.5,\"cmd\":\"quit\"}", "0 | {\"seq\":\"1\",\"cmd\":\"quit\"}", "0 | {\"seq\":1,\"cmd\":\"quit\"",
        "0 | {\"seq\":1,\"cmd\":\"quit\"} x", "0 | {\"seq\":1,\"seq\":1,\"cmd\":\"quit\"}",
        "0 | {\"seq\":2147483648,\"cmd\":\"quit\"}", "0 | {\"seq\":1e9999,\"cmd\":\"quit\"}",
        "4 | {\"seq\":4}", "4 | {\"seq\":4,\"cmd\":\"stop\"}", "4 | {\"seq\":4,\"cmd\":\"quit\",\"x\":1}",
        "4 | {\"seq\":4,\"cmd\":\"join\",\"count\":0,\"intervalMs\":0,\"viewDistance\":7}",
        "4 | {\"seq\":4,\"cmd\":\"join\",\"count\":10000,\"intervalMs\":0,\"viewDistance\":7}",
        "4 | {\"seq\":4,\"cmd\":\"join\",\"count\":1,\"intervalMs\":0,\"viewDistance\":33}",
        "4 | {\"seq\":4,\"cmd\":\"path\",\"movement\":{\"mode\":\"fly\"}}",
        "4 | {\"seq\":4,\"cmd\":\"path\",\"movement\":{\"mode\":\"stand\",\"sideBlocks\":4}}",
        "4 | {\"seq\":4,\"cmd\":\"path\",\"movement\":{\"mode\":\"square\",\"sideBlocks\":4,\"blocksPerTick\":0}}",
        "4 | {\"seq\":4,\"cmd\":\"path\",\"movement\":{\"mode\":\"square\",\"sideBlocks\":4,\"blocksPerTick\":0.29}}",
        "4 | {\"seq\":4,\"cmd\":\"measure\",\"step\":0,\"measureStartT\":9,\"buckets\":1,\"bucketMs\":1000}",
        "4 | {\"seq\":4,\"cmd\":\"measure\",\"step\":-1,\"measureStartT\":9,\"buckets\":1,\"bucketMs\":5000}",
    })
    void rejectsBadCommands(int seq, String text) {
        assertEquals(seq, assertThrows(Command.BadRequest.class, () -> Command.parse(text)).seq);
    }

    @Test
    void rejectsDeepNesting() {
        assertThrows(Command.BadRequest.class, () -> Command.parse("[".repeat(100_000)));
    }

    @Test
    void jsonOutputIsAsciiAndRoundTrips() throws IOException {
        String text = "踢出 \"原因\"\\ \n \uD83D\uDE00 \uD800";
        String json = Json.object("a", text, "b", 1.5, "c", null, "d", 3L, "e", true);
        assertTrue(json.chars().allMatch(c -> c >= 0x20 && c < 0x7f), json);
        var parsed = (java.util.Map<?, ?>) Json.parse(json);
        assertEquals(text.replace('\uD800', '\uFFFD'), parsed.get("a"));
        assertEquals("1.5", parsed.get("b").toString());
    }
}
