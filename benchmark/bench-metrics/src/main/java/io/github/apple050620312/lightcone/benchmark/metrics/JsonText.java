package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.List;

/** 只輸出 ASCII 的單行 JSON 物件。 */
final class JsonText {

    private final StringBuilder out;
    private boolean empty = true;

    JsonText(final StringBuilder out) {
        this.out = out;
        out.append('{');
    }

    JsonText number(final String name, final long value) {
        this.name(name).append(value);
        return this;
    }

    JsonText bool(final String name, final boolean value) {
        this.name(name).append(value);
        return this;
    }

    JsonText string(final String name, final String value) {
        quote(this.name(name), value);
        return this;
    }

    JsonText strings(final String name, final List<String> values) {
        final StringBuilder target = this.name(name).append('[');
        for (int i = 0; i < values.size(); ++i) {
            if (i > 0) {
                target.append(',');
            }
            quote(target, values.get(i));
        }
        target.append(']');
        return this;
    }

    /** 直接寫入已經是 JSON 的內容。 */
    JsonText raw(final String name, final String json) {
        this.name(name).append(json);
        return this;
    }

    /** 接在後面由呼叫端自行寫入值。 */
    StringBuilder name(final String name) {
        if (!this.empty) {
            this.out.append(',');
        }
        this.empty = false;
        return this.out.append('"').append(name).append("\":");
    }

    StringBuilder end() {
        return this.out.append('}');
    }

    static void quote(final StringBuilder out, final String value) {
        out.append('"');
        for (int i = 0; i < value.length(); ++i) {
            final char c = value.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c >= 0x20 && c < 0x7f) {
                out.append(c);
            } else {
                out.append(String.format("\\u%04x", (int) c));
            }
        }
        out.append('"');
    }

    /** 把非負整數除以 10 的 {@code digits} 次方，寫成沒有誤差的十進位小數。 */
    static void decimal(final StringBuilder out, final long value, final int digits) {
        long unit = 1L;
        for (int i = 0; i < digits; ++i) {
            unit *= 10L;
        }
        out.append(value / unit).append('.');
        long rest = value % unit;
        do {
            unit /= 10L;
            out.append((char) ('0' + rest / unit));
            rest %= unit;
        } while (rest != 0L);
    }
}
