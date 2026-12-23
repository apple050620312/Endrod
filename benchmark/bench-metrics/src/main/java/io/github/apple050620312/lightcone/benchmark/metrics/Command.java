package io.github.apple050620312.lightcone.benchmark.metrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 依 {@code metrics-command.schema.json} 解析的指令。 */
sealed interface Command {

    int seq();

    record Watch(int seq, int step, int windowSeconds) implements Command {
    }

    record Measure(int seq, int step, long startT, int buckets) implements Command {
    }

    record Close(int seq) implements Command {
    }

    /** 指令不符合 schema。 */
    final class BadRequest extends Exception {

        private static final long serialVersionUID = 1L;

        BadRequest(final String message) {
            super(message);
        }
    }

    Pattern SEQ = Pattern.compile("\"seq\"\\s*:\\s*([0-9]{1,10})(?![0-9.eE])");
    int BUCKET_MS = 5000;

    /** 從不合格的指令盡量找出 seq，讓錯誤能對應到指令；找不到時回傳 {@code fallback}。 */
    static int guessSeq(final String text, final int fallback) {
        final Matcher matcher = SEQ.matcher(text);
        if (matcher.find()) {
            final long seq = Long.parseLong(matcher.group(1));
            if (seq >= 1L && seq <= Integer.MAX_VALUE) {
                return (int) seq;
            }
        }
        return fallback;
    }

    static Command parse(final String[] arguments) throws BadRequest {
        if (arguments.length != 1) {
            throw new BadRequest("需要剛好一個不含空白的 JSON 參數，收到 " + arguments.length + " 個");
        }
        final JsonObject json = object(arguments[0]);
        final JsonElement name = json.get("cmd");
        if (name == null || !name.isJsonPrimitive() || !name.getAsJsonPrimitive().isString()) {
            throw new BadRequest("缺少 cmd");
        }
        final int seq = (int) integer(json, "seq", 1L, Integer.MAX_VALUE);
        switch (name.getAsString()) {
            case "watch" -> {
                onlyFields(json, Set.of("seq", "cmd", "step", "windowSeconds"));
                return new Watch(seq, (int) integer(json, "step", 0L, Integer.MAX_VALUE),
                    (int) integer(json, "windowSeconds", 5L, 60L));
            }
            case "measure" -> {
                onlyFields(json, Set.of("seq", "cmd", "step", "measureStartT", "buckets", "bucketMs"));
                integer(json, "bucketMs", BUCKET_MS, BUCKET_MS);
                return new Measure(seq, (int) integer(json, "step", 0L, Integer.MAX_VALUE),
                    integer(json, "measureStartT", 0L, Long.MAX_VALUE / 1_000_000_000L),
                    (int) integer(json, "buckets", 1L, 2880L));
            }
            case "close" -> {
                onlyFields(json, Set.of("seq", "cmd"));
                return new Close(seq);
            }
            default -> throw new BadRequest("未知的 cmd：" + name.getAsString());
        }
    }

    private static JsonObject object(final String text) throws BadRequest {
        try {
            final JsonReader reader = new JsonReader(new StringReader(text));
            reader.setStrictness(Strictness.STRICT);
            final JsonElement element = JsonParser.parseReader(reader);
            if (element.isJsonObject() && reader.peek() == JsonToken.END_DOCUMENT) {
                return element.getAsJsonObject();
            }
        } catch (final JsonParseException | IOException e) {
            throw new BadRequest("不是合格的 JSON：" + e.getMessage());
        }
        throw new BadRequest("指令必須是單一 JSON 物件");
    }

    private static void onlyFields(final JsonObject json, final Set<String> allowed) throws BadRequest {
        for (final String field : json.keySet()) {
            if (!allowed.contains(field)) {
                throw new BadRequest("未定義的欄位：" + field);
            }
        }
    }

    private static long integer(final JsonObject json, final String field, final long min, final long max)
        throws BadRequest {
        final JsonElement element = json.get(field);
        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            try {
                final long value = new BigDecimal(element.getAsString()).longValueExact();
                if (value >= min && value <= max) {
                    return value;
                }
            } catch (final ArithmeticException | NumberFormatException e) {
                // 不是整數，和超出範圍一樣處理
            }
        }
        throw new BadRequest(field + " 必須是 " + min + " 到 " + max + " 的整數");
    }
}
