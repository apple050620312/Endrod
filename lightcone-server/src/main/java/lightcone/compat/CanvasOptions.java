package lightcone.compat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CanvasMC 的設定和這裡的差別。每一項的預設值與種類寫在同一個套件的 {@code canvas-options.txt}。
 */
public final class CanvasOptions {

    public static final String WORLDS_FILE_NAME = "canvas-worlds.yml";
    public static final String WORLD_PATCH_FILE_NAME = "canvas-patch.yml";
    private static final String BARREL_ROWS = "purpur-containers.barrel-rows";
    private static final String ENDER_CHEST_ROWS = "purpur-containers.ender-chest-six-rows";
    /** 只給格式壞掉的檔案用，要先去掉註解。 */
    private static final Pattern RAW_ROWS = Pattern.compile("(?i)(?<![\\w-])(?:(barrel-rows)|ender-chest-six-rows)[\"']?\\s*:\\s*[\"']?([\\w.+-]+)");
    private static final int MAX_VALUE_LENGTH = 100;

    enum Kind {
        /** 這裡會照著做。 */
        READ,
        /** 不必對應，結果相同。 */
        SAME,
        /** 只影響速度或紀錄。 */
        SPEED,
        /** 改了之後遊戲行為不同，這裡沒有。 */
        DIFFERS,
        /** 直接啟動會掉東西。 */
        STOP
    }

    record Option(List<String> defaults, Kind kind, String note) {

        boolean isDefault(final Object value) {
            return this.defaults.stream().anyMatch(known -> known.equals("*") || same(known, value));
        }
    }

    /**
     * 一個檔案裡改過的項目。
     *
     * @param differences 每項一行，效果會和 CanvasMC 不同
     * @param speed 只影響速度或紀錄的有幾項
     */
    private record Changes(List<String> differences, int speed) {}

    private static final Map<String, Map<String, Option>> OPTIONS = load();

    private CanvasOptions() {}

    static Map<String, Option> options(final String fileName) {
        return OPTIONS.get(fileName);
    }

    /**
     * 木桶或終界箱超過 3 列時不可以啟動，多出來的物品會在第一次存檔時消失。要在寫入任何檔案、載入世界之前呼叫。
     *
     * @param ownFile 自己的設定檔，寫在說明裡
     */
    public static void checkContainers(final CanvasSettings server, final String ownFile) {
        final List<String> blocking = new ArrayList<>();
        final String broken = server.brokenText();
        final Map<String, Object> values = broken == null ? server.values() : rawRows(broken);
        values.forEach((key, value) -> {
            if (losesItems(key, value)) {
                blocking.add(line(CanvasSettings.FILE_NAME, key, value, options(CanvasSettings.FILE_NAME).get(key).note()));
            }
        });
        if (!blocking.isEmpty() && broken != null) {
            blocking.add("這個檔案的格式有問題，先修好它。");
        }
        if (!blocking.isEmpty()) {
            throw new CanvasContainerException("""
                停止啟動：CanvasMC 的設定讓木桶或終界箱超過 3 列，LightCone 只有 3 列，直接啟動會讓多出來的物品消失。世界與玩家的檔案都沒有動過。
                %s
                請選一種做法：
                  1. 要留下物品：換回 CanvasMC，把第 4 列以後的物品全部拿出來，把上面的設定改回預設值（barrel-rows: 3、ender-chest-six-rows: false），再換成 LightCone。
                  2. 不要那些物品：在 %s 把 compat.canvas-config 設為 false 再啟動，沒有這個檔案就新增，內容如下。第 4 列以後的物品會永久消失，其他 CanvasMC 的設定也不會再採用。
                compat:
                  canvas-config: false""".formatted(String.join("\n", blocking), ownFile));
        }
    }

    /** 只有權限那一項開著、沒有開 6 列時，CanvasMC 仍是 3 列。 */
    private static boolean losesItems(final String key, final Object value) {
        return switch (key) {
            case BARREL_ROWS -> moreThanThree(value);
            case ENDER_CHEST_ROWS -> same("true", value);
            default -> false;
        };
    }

    private static boolean moreThanThree(final Object rows) {
        try {
            return new BigDecimal(String.valueOf(rows).trim()).compareTo(BigDecimal.valueOf(3L)) > 0;
        } catch (final NumberFormatException ex) {
            return false;
        }
    }

    /** 格式壞掉時直接從原文找列數。同一項寫了好幾次時，留下會掉東西的那一個。 */
    private static Map<String, Object> rawRows(final String text) {
        final Map<String, Object> found = new LinkedHashMap<>();
        final Matcher matcher = RAW_ROWS.matcher(text.replaceAll("#[^\\r\\n]*", ""));
        while (matcher.find()) {
            final String key = matcher.group(1) != null ? BARREL_ROWS : ENDER_CHEST_ROWS;
            final String value = matcher.group(2).toLowerCase(Locale.ROOT);
            final String known = value.equals("yes") || value.equals("on") ? "true" : value; // YAML 的另外兩種寫法
            if (!found.containsKey(key) || losesItems(key, known)) {
                found.put(key, known);
            }
        }
        return found;
    }

    /** 啟動時印在主控台的說明，第一行是總結。 */
    public static List<String> describe(final CanvasSettings server, final CanvasSettings worlds) {
        final Changes first = changes(CanvasSettings.FILE_NAME, CanvasSettings.FILE_NAME, server);
        final Changes second = changes(WORLDS_FILE_NAME, WORLDS_FILE_NAME, worlds);
        final List<String> lines = new ArrayList<>();
        final int count = first.differences().size() + second.differences().size();
        if (count > 0) {
            lines.add("已讀取 CanvasMC 的設定。以下 " + count + " 項 LightCone 沒有，效果會和 CanvasMC 不同：");
            lines.addAll(first.differences());
            lines.addAll(second.differences());
        } else {
            lines.add("已讀取 CanvasMC 的設定");
        }
        final int speed = first.speed() + second.speed();
        if (speed > 0) {
            lines.add("另外有 " + speed + " 項改過的設定只影響速度或紀錄，沒有採用，不影響遊戲內容");
        }
        return lines;
    }

    /** @return 沒有差別時是空的 */
    public static List<String> describeWorld(final String world, final CanvasSettings patch) {
        final Changes changes = changes(WORLDS_FILE_NAME, WORLD_PATCH_FILE_NAME, patch);
        if (changes.differences().isEmpty()) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>();
        lines.add("世界 " + world + " 的 " + WORLD_PATCH_FILE_NAME + " 有 " + changes.differences().size() + " 項 LightCone 沒有，效果會和 CanvasMC 不同：");
        lines.addAll(changes.differences());
        return lines;
    }

    private static Changes changes(final String known, final String fileName, final CanvasSettings settings) {
        final Map<String, Option> options = options(known);
        final List<String> differences = new ArrayList<>();
        int speed = 0;
        for (final Map.Entry<String, Object> entry : settings.values().entrySet()) {
            final String key = entry.getKey();
            final Option option = options.get(key);
            if (option == null) {
                differences.add(line(fileName, key, entry.getValue(), "LightCone 不認得這一項"));
            } else if (!option.isDefault(entry.getValue())) {
                switch (option.kind()) {
                    case DIFFERS -> differences.add(line(fileName, key, entry.getValue(), option.note()));
                    case SPEED -> ++speed;
                    case STOP -> { // 會掉東西的由 checkContainers 處理，走到這裡的不會
                        if (key.equals(BARREL_ROWS)) {
                            differences.add(line(fileName, key, entry.getValue(), "木桶的列數，LightCone 固定 3 列"));
                        }
                    }
                    case READ, SAME -> {}
                }
            }
        }
        return new Changes(differences, speed);
    }

    private static String line(final String fileName, final String key, final Object value, final String note) {
        final String text = String.valueOf(value).replaceAll("\\s+", " ");
        return "  " + fileName + " 的 " + key + "：" + (text.length() > MAX_VALUE_LENGTH ? text.substring(0, MAX_VALUE_LENGTH) + "…" : text) + "（" + note + "）";
    }

    /** 數字 20 和 20.0 相同，大小寫不同也相同。 */
    private static boolean same(final String known, final Object value) {
        final String text = String.valueOf(value).trim();
        if (known.equalsIgnoreCase(text)) {
            return true;
        }
        try {
            return new BigDecimal(known).compareTo(new BigDecimal(text)) == 0;
        } catch (final NumberFormatException ex) {
            return false;
        }
    }

    private static Map<String, Map<String, Option>> load() {
        final Map<String, Map<String, Option>> files = new HashMap<>();
        try (final InputStream input = CanvasOptions.class.getResourceAsStream("canvas-options.txt")) {
            if (input == null) {
                throw new IllegalStateException("找不到 canvas-options.txt");
            }
            final BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            Map<String, Option> current = Map.of();
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("[")) {
                    current = new HashMap<>();
                    files.put(line.substring(1, line.indexOf(']')), current);
                    continue;
                }
                final int equals = line.indexOf(" = ");
                final String[] parts = line.substring(equals + 3).split(" \\| ", 3);
                current.put(line.substring(0, equals), new Option(List.of(parts[0].split(" / ")), Kind.valueOf(parts[1].toUpperCase(Locale.ROOT)), parts[2]));
            }
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return Map.copyOf(files);
    }
}
