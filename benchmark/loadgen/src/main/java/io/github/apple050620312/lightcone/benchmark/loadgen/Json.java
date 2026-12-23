package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 控制訊息用的最小 JSON 讀寫。讀出的型別是 Map、List、String、BigDecimal、Boolean 或 null。 */
final class Json {
    private static final int MAX_DEPTH = 32;

    private final String text;
    private int pos;

    private Json(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        Json json = new Json(text);
        Object value = json.value(0);
        json.space();
        if (json.pos != text.length()) {
            throw json.error("結尾有多餘的內容");
        }
        return value;
    }

    /** 依序放入欄位名稱與值，組成單行 JSON 物件。非 ASCII 字元一律寫成跳脫序列。 */
    static String object(Object... fields) {
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < fields.length; i += 2) {
            if (i > 0) {
                out.append(',');
            }
            write(out, fields[i]);
            out.append(':');
            write(out, fields[i + 1]);
        }
        return out.append('}').toString();
    }

    /** 已經是 JSON 的片段，寫出時不再跳脫。 */
    record Raw(String json) {}

    private static void write(StringBuilder out, Object value) {
        switch (value) {
            case null -> out.append("null");
            case Raw raw -> out.append(raw.json());
            case String s -> writeString(out, s);
            case Double d -> out.append(BigDecimal.valueOf(d).toPlainString());
            case Integer _, Long _, Boolean _ -> out.append(value);
            default -> throw new IllegalArgumentException("不支援的型別 " + value.getClass());
        }
    }

    private static void writeString(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20 || c > 0x7e) {
                boolean paired = Character.isHighSurrogate(c) && i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))
                    || Character.isLowSurrogate(c) && i > 0 && Character.isHighSurrogate(s.charAt(i - 1));
                out.append(String.format("\\u%04x", Character.isSurrogate(c) && !paired ? 0xfffd : (int) c));
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }

    private Object value(int depth) {
        if (depth > MAX_DEPTH) {
            throw error("巢狀太深");
        }
        space();
        if (pos == text.length()) {
            throw error("內容不完整");
        }
        return switch (text.charAt(pos)) {
            case '{' -> map(depth);
            case '[' -> list(depth);
            case '"' -> string();
            case 't' -> word("true", true);
            case 'f' -> word("false", false);
            case 'n' -> word("null", null);
            default -> number();
        };
    }

    private Map<String, Object> map(int depth) {
        Map<String, Object> result = new LinkedHashMap<>();
        pos++;
        space();
        if (accept('}')) {
            return result;
        }
        do {
            space();
            if (pos == text.length() || text.charAt(pos) != '"') {
                throw error("缺少欄位名稱");
            }
            String key = string();
            space();
            expect(':');
            if (result.containsKey(key)) {
                throw error("欄位重複");
            }
            result.put(key, value(depth + 1));
            space();
        } while (accept(','));
        expect('}');
        return result;
    }

    private List<Object> list(int depth) {
        List<Object> result = new ArrayList<>();
        pos++;
        space();
        if (accept(']')) {
            return result;
        }
        do {
            result.add(value(depth + 1));
            space();
        } while (accept(','));
        expect(']');
        return result;
    }

    private String string() {
        StringBuilder out = new StringBuilder();
        pos++;
        while (pos < text.length()) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return out.toString();
            }
            if (c < 0x20) {
                throw error("字串含有控制字元");
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            char escape = pos < text.length() ? text.charAt(pos++) : 0;
            switch (escape) {
                case '"', '\\', '/' -> out.append(escape);
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (pos + 4 > text.length() || !text.substring(pos, pos + 4).matches("[0-9a-fA-F]{4}")) {
                        throw error("跳脫序列錯誤");
                    }
                    out.append((char) Integer.parseInt(text, pos, pos + 4, 16));
                    pos += 4;
                }
                default -> throw error("跳脫序列錯誤");
            }
        }
        throw error("字串沒有結束");
    }

    private Object number() {
        int start = pos;
        while (pos < text.length() && "+-.0123456789eE".indexOf(text.charAt(pos)) >= 0) {
            pos++;
        }
        String literal = text.substring(start, pos);
        if (!literal.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]{1,4})?")) {
            throw error("不是有效的值");
        }
        return new BigDecimal(literal);
    }

    private Object word(String word, Object value) {
        if (!text.startsWith(word, pos)) {
            throw error("不是有效的值");
        }
        pos += word.length();
        return value;
    }

    private void space() {
        while (pos < text.length() && " \t\r\n".indexOf(text.charAt(pos)) >= 0) {
            pos++;
        }
    }

    private boolean accept(char c) {
        if (pos < text.length() && text.charAt(pos) == c) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(char c) {
        if (!accept(c)) {
            throw error("缺少 " + c);
        }
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("JSON 第 " + (pos + 1) + " 個字元：" + message);
    }
}
