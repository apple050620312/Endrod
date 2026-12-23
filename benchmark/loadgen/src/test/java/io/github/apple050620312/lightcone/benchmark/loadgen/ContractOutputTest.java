package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 用契約的驗證程式檢查實際輸出。其他元件的檔案沿用契約附的範例 run。 */
class ContractOutputTest {
    private static final Path CONTRACT = Path.of("../contract");

    @TempDir
    Path dir;

    private static Path python() {
        return Stream.of("../../.venv/Scripts/python.exe", "../../.venv/bin/python").map(Path::of)
            .filter(Files::exists).findFirst().orElse(null);
    }

    @Test
    @Timeout(60)
    void outputPassesTheContractValidator() throws Exception {
        Path python = python();
        Assumptions.assumeTrue(python != null, "沒有專案的 Python 環境");
        List<String> transcript;
        try (FakeServer server = new FakeServer(new FakeServer.Config());
            Harness harness = new Harness(Files.createDirectory(dir.resolve("out")), server.port(), EventLoop.Timeouts.DEFAULT)) {
            harness.join(2, 50);
            harness.expectReply("path_set", harness.send("\"cmd\":\"path\",\"movement\":{\"mode\":\"stand\"}"));
            int seq = harness.measure(0, 1000, 2);
            harness.expectReply("measuring", seq);
            Thread.sleep(8000);
            server.sessions.get("b0001").kick("測試 \uD83D\uDE00 " + "長".repeat(300));
            harness.expect("player_left");
            harness.expectReply("measured", seq);
            harness.expectReply("left", harness.send("\"cmd\":\"leave\""));
            harness.quit();
            transcript = harness.transcript;
        }

        Path run = Files.createDirectory(dir.resolve("run"));
        Path example = CONTRACT.resolve("examples/run-dir");
        try (Stream<Path> files = Files.list(example)) {
            for (Path file : files.toList()) {
                Files.copy(file, run.resolve(file.getFileName()));
            }
        }
        Files.copy(dir.resolve("out/loadgen.ndjson"), run.resolve("loadgen.ndjson"), StandardCopyOption.REPLACE_EXISTING);
        // 範例的時間已經固定，把這次的往來接在其他元件之後，時間往後平移
        List<String> control = new ArrayList<>(Files.readAllLines(example.resolve("control.ndjson")).stream()
            .filter(line -> !line.contains("\"ch\":\"loadgen\"") && !line.contains("\"ch\": \"loadgen\"")).toList());
        transcript.forEach(line -> control.add(shift(line)));
        Files.write(run.resolve("control.ndjson"), control);

        Process process = new ProcessBuilder(python.toString(), CONTRACT.resolve("validate.py").toString(),
            "--run-dir", run.toString()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    private static String shift(String line) {
        int comma = line.indexOf(',');
        return "{\"t\":" + (1_000_000_000L + Long.parseLong(line, "{\"t\":".length(), comma, 10)) + line.substring(comma);
    }
}
