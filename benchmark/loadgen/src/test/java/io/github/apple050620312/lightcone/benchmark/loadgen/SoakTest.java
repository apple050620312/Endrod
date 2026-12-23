package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** loadgen 跑在獨立的程序，量到的 CPU 與記憶體才不會混入假伺服器。 */
@Tag("soak")
class SoakTest {
    private static final int BOTS = 100;
    private static final int SECONDS = 60;
    private static final int PACKETS_PER_TICK = 20;

    @TempDir
    Path dir;

    @Test
    @Timeout(180)
    void hundredBotsStayConnected() throws Exception {
        FakeServer.Config config = new FakeServer.Config();
        config.chunks = 225;
        long t0 = System.currentTimeMillis();
        try (FakeServer server = new FakeServer(config)) {
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:+UseSerialGC", "-Xmx64m", "-cp", Path.of("build/classes/java/main").toString(), Main.class.getName(),
                "--host", "127.0.0.1", "--port", "" + server.port(), "--run-dir", dir.toString(), "--run-id",
                "001_A_soak", "--t0-unix-ms", "" + t0).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            Thread traffic = Thread.ofPlatform().daemon().start(() -> traffic(server));
            try (Writer in = process.outputWriter(StandardCharsets.UTF_8);
                BufferedReader out = process.inputReader(StandardCharsets.UTF_8)) {
                expect(out, "ready");
                send(in, "{\"seq\":1,\"cmd\":\"join\",\"count\":" + BOTS + ",\"intervalMs\":50,\"viewDistance\":7}");
                for (int i = 0; i < BOTS; i++) {
                    expect(out, "joined");
                }
                expect(out, "bots_ready");
                send(in, "{\"seq\":2,\"cmd\":\"path\",\"movement\":{\"mode\":\"square\",\"sideBlocks\":16,\"blocksPerTick\":0.2}}");
                expect(out, "path_set");

                long start = System.currentTimeMillis() - t0 + 1000;
                send(in, "{\"seq\":3,\"cmd\":\"measure\",\"step\":0,\"measureStartT\":" + start + ",\"buckets\":"
                    + SECONDS / 5 + ",\"bucketMs\":5000}");
                expect(out, "measuring");
                Thread.sleep(1000);
                Duration before = process.toHandle().info().totalCpuDuration().orElseThrow();
                long from = System.nanoTime();
                Map<?, ?> measured = expect(out, "measured");
                double cores = process.toHandle().info().totalCpuDuration().orElseThrow().minus(before).toNanos()
                    / (double) (System.nanoTime() - from);
                String memory = memory(process.pid());

                send(in, "{\"seq\":4,\"cmd\":\"leave\"}");
                assertEquals("" + BOTS, "" + expect(out, "left").get("count"));
                send(in, "{\"seq\":5,\"cmd\":\"quit\"}");
                expect(out, "bye");
                assertEquals(0, process.waitFor());
                System.out.printf("%d 個 bot、%d 秒：啟動到量測前 CPU %.2f 秒，量測中 %.4f 個邏輯處理器，記憶體 %s，minMovesPerSec %s%n",
                    BOTS, SECONDS, before.toNanos() / 1e9, cores, memory, measured.get("minMovesPerSec"));
                assertTrue(Double.parseDouble("" + measured.get("minMovesPerSec")) >= 19.5, "" + measured);
                assertEquals("" + BOTS * SECONDS / 5, "" + ((Map<?, ?>) measured.get("lines")).get("rate"));
            } finally {
                traffic.interrupt();
                process.destroy();
            }
            assertEquals(java.util.List.of(), server.errors);
            // 確認流量真的有送達，資源數字才有意義
            for (String line : Files.readAllLines(dir.resolve("loadgen.ndjson"))) {
                Map<?, ?> row = (Map<?, ?>) Json.parse(line);
                if ("rate".equals(row.get("type"))) {
                    assertTrue(Integer.parseInt("" + row.get("packetsIn")) >= PACKETS_PER_TICK * 50, line);
                }
            }
            for (FakeServer.Session session : server.sessions.values()) {
                assertTrue(session.keepAlives.size() >= SECONDS / 15, "keep alive 回覆 " + session.keepAlives.size());
            }
        }
    }

    /** 每 50 毫秒送一批實體移動，每 15 秒送 keep alive，接近一般伺服器的節奏。 */
    private static void traffic(FakeServer server) {
        long next = System.nanoTime();
        for (int tick = 0; !Thread.currentThread().isInterrupted(); tick++) {
            for (FakeServer.Session session : server.sessions.values()) {
                session.keepMoves = false;
                if (!session.inPlay || session.ended) {
                    continue;
                }
                try {
                    FakeServer.Out batch = new FakeServer.Out();
                    for (int i = 0; i < PACKETS_PER_TICK; i++) {
                        session.frame(batch, 0x35, o -> o.write(new byte[12]));
                    }
                    if (tick % 300 == 0) {
                        long id = tick;
                        session.frame(batch, 0x2d, o -> o.writeLong(id));
                    }
                    session.deliver(batch);
                } catch (IOException e) {
                    // 測試結束時連線會先關閉
                }
            }
            next += EventLoop.TICK_NANOS;
            java.util.concurrent.locks.LockSupport.parkNanos(next - System.nanoTime());
        }
    }

    private static void send(Writer in, String line) throws IOException {
        in.write(line + "\n");
        in.flush();
    }

    private static Map<?, ?> expect(BufferedReader out, String event) throws IOException {
        String line = out.readLine();
        Map<?, ?> message = (Map<?, ?>) Json.parse(String.valueOf(line));
        assertEquals(event, message.get("event"), line);
        return message;
    }

    /** 程序占用的實體記憶體；取得的方式依作業系統不同。 */
    private static String memory(long pid) throws IOException {
        Path status = Path.of("/proc/" + pid + "/status");
        if (Files.exists(status)) {
            try (var lines = Files.lines(status)) {
                return lines.filter(line -> line.startsWith("VmRSS")).findFirst().orElse("不明");
            }
        }
        Process process = new ProcessBuilder("tasklist", "/FI", "PID eq " + pid, "/FO", "CSV", "/NH").start();
        String[] columns = new String(process.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).split("\"");
        return columns.length > 9 ? columns[9] : "不明";
    }
}
