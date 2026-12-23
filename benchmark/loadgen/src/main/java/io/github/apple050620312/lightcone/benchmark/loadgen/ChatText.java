package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 從踢出訊息取出可讀的文字。登入階段是 JSON，其他階段是 NBT。 */
final class ChatText {
    private static final int MAX_DEPTH = 32;

    private ChatText() {}

    static String fromJson(String json) {
        try {
            return flatten(Json.parse(json));
        } catch (IllegalArgumentException e) {
            return json;
        }
    }

    static String fromNbt(PacketReader reader) {
        try {
            DataInputStream in = new DataInputStream(reader.stream());
            return flatten(value(in, in.readUnsignedByte(), 0));
        } catch (IOException e) {
            return "（無法解析的踢出訊息）";
        }
    }

    private static String flatten(Object component) {
        return switch (component) {
            case String s -> s;
            case List<?> parts -> join(parts);
            case Map<?, ?> fields -> {
                StringBuilder out = new StringBuilder();
                for (String key : List.of("text", "translate", "")) {
                    if (fields.get(key) instanceof String s) {
                        out.append(s);
                    }
                }
                if (fields.get("with") instanceof List<?> with && !with.isEmpty()) {
                    out.append(" [").append(join(with)).append(']');
                }
                if (fields.get("extra") instanceof List<?> extra) {
                    out.append(join(extra));
                }
                yield out.toString();
            }
            case null, default -> String.valueOf(component);
        };
    }

    private static String join(List<?> parts) {
        StringBuilder out = new StringBuilder();
        for (Object part : parts) {
            out.append(flatten(part));
        }
        return out.toString();
    }

    private static Object value(DataInputStream in, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("巢狀太深");
        }
        return switch (type) {
            case 1 -> in.readByte();
            case 2 -> in.readShort();
            case 3 -> in.readInt();
            case 4 -> in.readLong();
            case 5 -> in.readFloat();
            case 6 -> in.readDouble();
            case 7 -> array(in, 1);
            case 8 -> in.readUTF();
            case 9 -> {
                int element = in.readUnsignedByte();
                int count = in.readInt();
                List<Object> list = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    list.add(value(in, element, depth + 1));
                }
                yield list;
            }
            case 10 -> {
                Map<String, Object> map = new LinkedHashMap<>();
                for (int child = in.readUnsignedByte(); child != 0; child = in.readUnsignedByte()) {
                    map.put(in.readUTF(), value(in, child, depth + 1));
                }
                yield map;
            }
            case 11 -> array(in, 4);
            case 12 -> array(in, 8);
            default -> throw new IOException("不認得的 NBT 型別");
        };
    }

    private static String array(DataInputStream in, int width) throws IOException {
        in.skipNBytes(Math.max(0, (long) in.readInt() * width));
        return "";
    }
}
