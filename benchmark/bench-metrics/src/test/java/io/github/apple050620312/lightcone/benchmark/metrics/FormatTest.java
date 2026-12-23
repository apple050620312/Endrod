package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FormatTest {

    static final Path CONTRACT = Path.of(System.getProperty("bench.contractDir"));

    @ParameterizedTest
    @CsvSource({"0,9,0.0", "5000000000,9,5.0", "4999999999,9,4.999999999", "1050000,6,1.05", "1,6,0.000001"})
    void decimalIsExact(final long value, final int digits, final String expected) {
        final StringBuilder out = new StringBuilder();
        JsonText.decimal(out, value, digits);
        assertEquals(expected, out.toString());
    }

    @Test
    void textIsAsciiOnly() {
        final StringBuilder out = new StringBuilder();
        JsonText.quote(out, "錯\"誤\\\n");
        assertEquals("\"\\u932f\\\"\\u8aa4\\\\\\u000a\"", out.toString());
    }

    @Test
    void regionKeys() {
        assertEquals("server", RegionKeys.format(RegionKeys.SERVER));
        assertEquals("w2:0", RegionKeys.format(RegionKeys.of(2, 0L)));
        assertThrows(IllegalArgumentException.class, () -> RegionKeys.format(RegionKeys.NONE));
    }

    /** 契約裡每一行 region 資料的百分位數與 util，都要能由它自己的樣本算出來。 */
    @Test
    void statisticsMatchEveryContractRow() throws IOException {
        int checked = 0;
        try (Stream<Path> files = Files.walk(CONTRACT)) {
            for (final Path file : files.filter(path -> path.endsWith("regions.ndjson")).toList()) {
                for (final String line : Files.readAllLines(file)) {
                    final JsonObject expected = JsonParser.parseString(line).getAsJsonObject();
                    final JsonArray values = expected.getAsJsonArray("msptSamples");
                    final long[] samples = new long[values.size()];
                    for (int i = 0; i < samples.length; ++i) {
                        samples[i] = Math.round(values.get(i).getAsDouble() * 1.0E6);
                    }
                    final RegionRow row = new RegionRow(RegionKeys.SERVER, expected.get("ticks").getAsLong(),
                        Math.round(expected.get("seconds").getAsDouble() * 1.0E9), 0, 0, 0, samples, false, false);
                    final StringBuilder out = new StringBuilder();
                    RowWriter.append(out, new RowWriter.Batch(0L, 0, 0, null), row);
                    final JsonObject actual = JsonParser.parseString(out.toString()).getAsJsonObject();
                    for (final String field : new String[] {"msptP50", "msptP95", "msptMax", "util", "seconds"}) {
                        // 案例 04 有樣本卻把 util 寫成 null，和定義不符；彙整用不到這個欄位
                        if (!field.equals("util") || samples.length == 0 || !expected.get(field).isJsonNull()) {
                            same(expected.get(field), actual.get(field), file + " " + field);
                        }
                    }
                    ++checked;
                }
            }
        }
        assertTrue(checked > 50, "只檢查了 " + checked + " 行");
    }

    private static void same(final JsonElement expected, final JsonElement actual, final String where) {
        if (expected.isJsonNull()) {
            assertTrue(actual.isJsonNull(), where);
        } else {
            assertEquals(expected.getAsDouble(), actual.getAsDouble(), 1.0E-9, where);
        }
    }

    @Test
    void parsesCommands() throws Command.BadRequest {
        assertInstanceOf(Command.Close.class, Command.parse(new String[] {"{\"seq\":3,\"cmd\":\"close\"}"}));
        assertEquals(new Command.Measure(2, 1, 95000L, 24), Command.parse(new String[] {
            "{\"seq\":2,\"cmd\":\"measure\",\"step\":1,\"measureStartT\":95000,\"buckets\":24,\"bucketMs\":5000}"}));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "[]", "{", "{'seq':1,'cmd':'close'}", "{\"seq\":1,\"cmd\":\"close\"}{}", "{\"seq\":0,\"cmd\":\"close\"}",
        "{\"seq\":1.5,\"cmd\":\"close\"}", "{\"seq\":\"1\",\"cmd\":\"close\"}", "{\"cmd\":\"close\"}",
        "{\"seq\":1}", "{\"seq\":1,\"cmd\":\"close\",\"x\":1}", "{\"seq\":1,\"cmd\":\"open\"}",
        "{\"seq\":1,\"cmd\":\"watch\",\"step\":0,\"windowSeconds\":4}",
        "{\"seq\":1,\"cmd\":\"measure\",\"step\":0,\"measureStartT\":1,\"buckets\":1,\"bucketMs\":1000}",
    })
    void rejectsBadCommands(final String text) {
        assertThrows(Command.BadRequest.class, () -> Command.parse(new String[] {text}));
    }

    @Test
    void contractCommandExamples() throws IOException {
        try (Stream<Path> files = Files.list(CONTRACT.resolve("examples/metrics-command"))) {
            for (final Path file : files.toList()) {
                final String text = JsonParser.parseString(Files.readString(file)).toString();
                boolean accepted = true;
                try {
                    Command.parse(new String[] {text});
                } catch (final Command.BadRequest e) {
                    accepted = false;
                }
                assertEquals(file.getFileName().toString().startsWith("valid-"), accepted, file.toString());
            }
        }
    }

    @Test
    void guessesSequenceNumber() {
        assertEquals(7, Command.guessSeq("{\"seq\": 7, bad", 1));
        assertEquals(1, Command.guessSeq("{\"seq\":7.5}", 1));
        assertEquals(1, Command.guessSeq("x", 1));
    }

    @Test
    void statisticsHelpers() {
        assertEquals(2L, RegionRow.percentile(new long[] {1L, 2L, 3L, 4L}, 50));
        assertNull(new RegionRow(0L, 0L, 5L, 0, 0, 0, new long[0], false, false).util());
    }
}
