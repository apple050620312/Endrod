package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** stdin 的指令，欄位與範圍依照 loadgen-command.schema.json。 */
sealed interface Command {
    int BUCKET_MS = 5000;

    /** 時間上限。schema 沒有上限，這裡限制在換算奈秒時不會溢位的範圍。 */
    long MAX_T = 4_000_000_000_000L;

    int seq();

    record Join(int seq, int count, int intervalMs, int viewDistance) implements Command {}

    record Path(int seq, Movement movement) implements Command {}

    record Measure(int seq, int step, long measureStartT, int buckets) implements Command {}

    record Leave(int seq) implements Command {}

    record Quit(int seq) implements Command {}

    /** {@code seq} 為 0 代表連編號都讀不到，無法回覆這個指令。 */
    final class BadRequest extends Exception {
        final int seq;

        BadRequest(int seq, String message) {
            super(message);
            this.seq = seq;
        }
    }

    static Command parse(String line) throws BadRequest {
        int seq = 0;
        try {
            if (!(Json.parse(line) instanceof Map<?, ?> fields)) {
                throw new IllegalArgumentException("指令必須是 JSON 物件");
            }
            seq = (int) integer(fields, "seq", 1, Integer.MAX_VALUE);
            if (!(fields.get("cmd") instanceof String cmd)) {
                throw new IllegalArgumentException("缺少 cmd");
            }
            return switch (cmd) {
                case "join" -> {
                    only(fields, "count", "intervalMs", "viewDistance");
                    yield new Join(seq, (int) integer(fields, "count", 1, 9999),
                        (int) integer(fields, "intervalMs", 0, 10000), (int) integer(fields, "viewDistance", 2, 32));
                }
                case "path" -> {
                    only(fields, "movement");
                    yield new Path(seq, movement(fields.get("movement")));
                }
                case "measure" -> {
                    only(fields, "step", "measureStartT", "buckets", "bucketMs");
                    integer(fields, "bucketMs", BUCKET_MS, BUCKET_MS);
                    yield new Measure(seq, (int) integer(fields, "step", 0, Integer.MAX_VALUE),
                        integer(fields, "measureStartT", 0, MAX_T), (int) integer(fields, "buckets", 1, 2880));
                }
                case "leave" -> {
                    only(fields);
                    yield new Leave(seq);
                }
                case "quit" -> {
                    only(fields);
                    yield new Quit(seq);
                }
                default -> throw new IllegalArgumentException("不認得的 cmd");
            };
        } catch (IllegalArgumentException e) {
            throw new BadRequest(seq, e.getMessage());
        }
    }

    private static Movement movement(Object value) {
        if (!(value instanceof Map<?, ?> fields)) {
            throw new IllegalArgumentException("movement 必須是物件");
        }
        if ("stand".equals(fields.get("mode"))) {
            exactly(fields, Set.of("mode"));
            return Movement.STAND;
        }
        if ("square".equals(fields.get("mode"))) {
            exactly(fields, Set.of("mode", "sideBlocks", "blocksPerTick"));
            BigDecimal speed = number(fields, "blocksPerTick");
            if (speed.signum() <= 0 || speed.compareTo(new BigDecimal("0.28")) > 0) {
                throw new IllegalArgumentException("blocksPerTick 超出範圍");
            }
            return new Movement((int) integer(fields, "sideBlocks", 2, 256), speed.doubleValue());
        }
        throw new IllegalArgumentException("不認得的 movement.mode");
    }

    private static void only(Map<?, ?> fields, String... names) {
        Set<String> allowed = new HashSet<>(List.of(names));
        allowed.add("seq");
        allowed.add("cmd");
        exactly(fields, allowed);
    }

    private static void exactly(Map<?, ?> fields, Set<String> names) {
        if (!fields.keySet().equals(names)) {
            throw new IllegalArgumentException("欄位必須剛好是 " + names.stream().sorted().toList());
        }
    }

    private static BigDecimal number(Map<?, ?> fields, String name) {
        if (!(fields.get(name) instanceof BigDecimal value)) {
            throw new IllegalArgumentException(name + " 必須是數字");
        }
        return value;
    }

    private static long integer(Map<?, ?> fields, String name, long min, long max) {
        BigDecimal value = number(fields, name);
        if (value.compareTo(BigDecimal.valueOf(min)) < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0
            || value.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException(name + " 必須是 " + min + " 到 " + max + " 的整數");
        }
        return value.longValueExact();
    }
}
