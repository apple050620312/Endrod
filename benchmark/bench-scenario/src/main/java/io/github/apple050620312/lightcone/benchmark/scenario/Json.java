package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 嚴格的 JSON 讀取，以及只含 ASCII 的單行輸出。格式錯誤一律丟出 {@link IllegalArgumentException}。 */
final class Json {

    private Json() {}

    static JsonObject parseObject(final String text) {
        final JsonReader reader = new JsonReader(new StringReader(text));
        reader.setStrictness(Strictness.STRICT);
        try {
            final JsonElement element = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException("JSON 後面還有多餘的內容");
            }
            if (!element.isJsonObject()) {
                throw new IllegalArgumentException("最外層必須是 JSON 物件");
            }
            return element.getAsJsonObject();
        } catch (final IOException | JsonParseException e) {
            throw new IllegalArgumentException("不是合法的 JSON：" + e.getMessage(), e);
        }
    }

    static String ascii(final JsonObject object) {
        final String text = object.toString();
        final StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ++i) {
            final char c = text.charAt(i);
            if (c < 0x7F) {
                out.append(c);
            } else {
                out.append(String.format("\\u%04x", (int) c));
            }
        }
        return out.toString();
    }

    /** 逐一取出欄位，最後用 {@link #end()} 確認沒有未定義的欄位。 */
    static final class Fields {

        private final JsonObject object;
        private final String path;
        private final Set<String> used = new HashSet<>();

        Fields(final JsonObject object, final String path) {
            this.object = object;
            this.path = path;
        }

        void end() {
            for (final String key : this.object.keySet()) {
                if (!this.used.contains(key)) {
                    throw new IllegalArgumentException(this.name(key) + " 是未定義的欄位");
                }
            }
        }

        long integer(final String key, final long min, final long max) {
            final JsonPrimitive value = this.primitive(key);
            if (!value.isNumber()) {
                throw this.wrong(key, "必須是整數");
            }
            return this.integer(value, key, min, max);
        }

        int intValue(final String key, final int min, final int max) {
            return (int) this.integer(key, min, max);
        }

        double number(final String key, final double min, final double max) {
            final JsonPrimitive value = this.primitive(key);
            if (!value.isNumber() || value.getAsDouble() < min || value.getAsDouble() > max) {
                throw this.wrong(key, "必須是 " + min + "～" + max + " 的數字");
            }
            return value.getAsDouble();
        }

        boolean bool(final String key) {
            final JsonPrimitive value = this.primitive(key);
            if (!value.isBoolean()) {
                throw this.wrong(key, "必須是 true 或 false");
            }
            return value.getAsBoolean();
        }

        String string(final String key, final String pattern) {
            final JsonPrimitive value = this.primitive(key);
            if (!value.isString() || !value.getAsString().matches(pattern)) {
                throw this.wrong(key, "必須符合 " + pattern);
            }
            return value.getAsString();
        }

        Fields object(final String key) {
            final JsonElement value = this.require(key);
            if (!value.isJsonObject()) {
                throw this.wrong(key, "必須是物件");
            }
            return new Fields(value.getAsJsonObject(), this.name(key));
        }

        List<Fields> objects(final String key, final int min, final int max) {
            final JsonArray array = this.array(key, min, max);
            final List<Fields> out = new ArrayList<>(array.size());
            for (int i = 0; i < array.size(); ++i) {
                if (!array.get(i).isJsonObject()) {
                    throw this.wrong(key, "的每一項都必須是物件");
                }
                out.add(new Fields(array.get(i).getAsJsonObject(), this.name(key) + "[" + i + "]"));
            }
            return out;
        }

        List<Integer> integers(final String key, final int minSize, final int maxSize, final int min, final int max) {
            final List<Integer> out = new ArrayList<>();
            for (final JsonElement element : this.array(key, minSize, maxSize)) {
                if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
                    throw this.wrong(key, "的每一項都必須是整數");
                }
                out.add((int) this.integer(element.getAsJsonPrimitive(), key, min, max));
            }
            return out;
        }

        int size() {
            return this.object.size();
        }

        private long integer(final JsonPrimitive value, final String key, final long min, final long max) {
            final long parsed;
            try {
                parsed = value.getAsBigDecimal().longValueExact();
            } catch (final ArithmeticException | NumberFormatException e) {
                throw this.wrong(key, "必須是整數");
            }
            if (parsed < min || parsed > max) {
                throw this.wrong(key, "必須在 " + min + "～" + max + " 之間");
            }
            return parsed;
        }

        private JsonArray array(final String key, final int min, final int max) {
            final JsonElement value = this.require(key);
            if (!value.isJsonArray() || value.getAsJsonArray().size() < min || value.getAsJsonArray().size() > max) {
                throw this.wrong(key, "必須是 " + min + "～" + max + " 項的陣列");
            }
            return value.getAsJsonArray();
        }

        private JsonPrimitive primitive(final String key) {
            final JsonElement value = this.require(key);
            if (!value.isJsonPrimitive()) {
                throw this.wrong(key, "型別錯誤");
            }
            return value.getAsJsonPrimitive();
        }

        private JsonElement require(final String key) {
            this.used.add(key);
            final JsonElement value = this.object.get(key);
            if (value == null) {
                throw this.wrong(key, "不存在");
            }
            return value;
        }

        private String name(final String key) {
            return this.path.isEmpty() ? key : this.path + "." + key;
        }

        private IllegalArgumentException wrong(final String key, final String problem) {
            return new IllegalArgumentException(this.name(key) + " " + problem);
        }
    }
}
