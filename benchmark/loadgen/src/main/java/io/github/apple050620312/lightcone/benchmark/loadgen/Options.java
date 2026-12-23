package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 啟動參數。沒有位址欄位：連線對象固定是 {@link #HOST}，其他值在這裡就會被拒絕。 */
record Options(int port, Path runDir, String runId, long t0UnixMs) {
    static final String HOST = "127.0.0.1";

    private static final List<String> NAMES = List.of("--host", "--port", "--run-dir", "--run-id", "--t0-unix-ms");
    private static final Pattern RUN_ID = Pattern.compile("[0-9]{3}_[A-Z]_[A-Za-z0-9]+(-[A-Za-z0-9]+)*");

    static Options parse(String[] args) {
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            if (!NAMES.contains(args[i])) {
                throw new IllegalArgumentException("不認得的參數：" + args[i]);
            }
            if (i + 1 == args.length) {
                throw new IllegalArgumentException(args[i] + " 缺少值");
            }
            if (values.put(args[i], args[i + 1]) != null) {
                throw new IllegalArgumentException(args[i] + " 重複");
            }
        }
        for (String name : NAMES) {
            if (!values.containsKey(name)) {
                throw new IllegalArgumentException("缺少參數 " + name);
            }
        }
        if (!HOST.equals(values.get("--host"))) {
            throw new IllegalArgumentException("--host 只接受 " + HOST);
        }
        if (!RUN_ID.matcher(values.get("--run-id")).matches()) {
            throw new IllegalArgumentException("--run-id 格式錯誤");
        }
        long port = number(values, "--port", 65535);
        if (port == 0) {
            throw new IllegalArgumentException("--port 超出範圍");
        }
        Path runDir;
        try {
            runDir = Path.of(values.get("--run-dir"));
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("--run-dir 不是有效的路徑");
        }
        if (!Files.isDirectory(runDir)) {
            throw new IllegalArgumentException("--run-dir 不存在");
        }
        return new Options((int) port, runDir, values.get("--run-id"), number(values, "--t0-unix-ms", Command.MAX_T));
    }

    private static long number(Map<String, String> values, String name, long max) {
        String text = values.get(name);
        if (!text.matches("[0-9]{1,15}") || Long.parseLong(text) > max) {
            throw new IllegalArgumentException(name + " 必須是 0 到 " + max + " 的整數");
        }
        return Long.parseLong(text);
    }
}
