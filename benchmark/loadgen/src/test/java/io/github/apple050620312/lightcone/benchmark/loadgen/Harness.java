package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** 扮演 runner：透過 stdin／stdout 操作 loadgen，並留下往來紀錄。 */
final class Harness implements AutoCloseable {
    static final EventLoop.Timeouts FAST = new EventLoop.Timeouts(2000, 4000);

    final Path runDir;
    final long t0 = System.currentTimeMillis();
    /** control.ndjson 格式的往來紀錄。 */
    final List<String> transcript = new ArrayList<>();
    private final BlockingQueue<String> output = new LinkedBlockingQueue<>();
    private final OutputStream input;
    private final CompletableFuture<Integer> exit = new CompletableFuture<>();
    private int seq;

    Harness(Path runDir, int port, EventLoop.Timeouts timeouts) throws IOException {
        this.runDir = runDir;
        PipedInputStream in = new PipedInputStream(1 << 16);
        input = new PipedOutputStream(in);
        OutputStream lines = new OutputStream() {
            private final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();

            @Override
            public synchronized void write(int b) {
                if (b == '\n') {
                    String text = line.toString(StandardCharsets.UTF_8);
                    line.reset();
                    synchronized (transcript) {
                        transcript.add(control("evt", text));
                    }
                    output.add(text);
                } else {
                    line.write(b);
                }
            }
        };
        String[] args = {"--host", "127.0.0.1", "--port", "" + port, "--run-dir", runDir.toString(), "--run-id",
            "001_A_test", "--t0-unix-ms", "" + t0};
        Thread.ofPlatform().daemon().start(() -> exit.complete(Main.run(args, in, lines, timeouts)));
    }

    private String control(String dir, String message) {
        return "{\"t\":" + (System.currentTimeMillis() - t0) + ",\"ch\":\"loadgen\",\"dir\":\"" + dir + "\",\"msg\":"
            + message + "}";
    }

    /** 送出原始內容，不記錄也不編號。 */
    void raw(String line) throws IOException {
        input.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        input.flush();
    }

    int send(String fields) throws IOException {
        String line = "{\"seq\":" + ++seq + "," + fields + "}";
        synchronized (transcript) {
            transcript.add(control("cmd", line));
        }
        raw(line);
        return seq;
    }

    void closeInput() throws IOException {
        input.close();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> next(int seconds) throws InterruptedException {
        String line = output.poll(seconds, TimeUnit.SECONDS);
        if (line == null) {
            throw new AssertionError("等不到事件，往來紀錄：\n" + String.join("\n", transcript));
        }
        return (Map<String, Object>) Json.parse(line);
    }

    /** 下一個事件必須是指定的種類。 */
    Map<String, Object> expect(String event) throws InterruptedException {
        Map<String, Object> message = next(20);
        if (!event.equals(message.get("event"))) {
            throw new AssertionError("預期 " + event + "，收到 " + message);
        }
        return message;
    }

    Map<String, Object> expectReply(String event, int seq) throws InterruptedException {
        Map<String, Object> message = expect(event);
        if (!("" + seq).equals("" + message.get("seq"))) {
            throw new AssertionError("預期 seq " + seq + "，收到 " + message);
        }
        return message;
    }

    void expectError(int seq, String code, boolean recoverable) throws InterruptedException {
        Map<String, Object> message = expectReply("error", seq);
        if (!code.equals(message.get("code")) || !message.get("recoverable").equals(recoverable)) {
            throw new AssertionError("預期 " + code + "，收到 " + message);
        }
    }

    void join(int count, int intervalMs) throws Exception {
        expect("ready");
        int join = send("\"cmd\":\"join\",\"count\":" + count + ",\"intervalMs\":" + intervalMs + ",\"viewDistance\":7");
        for (int i = 0; i < count; i++) {
            expect("joined");
        }
        expectReply("bots_ready", join);
    }

    int measure(int step, int leadMs, int buckets) throws Exception {
        return send("\"cmd\":\"measure\",\"step\":" + step + ",\"measureStartT\":"
            + (System.currentTimeMillis() - t0 + leadMs) + ",\"buckets\":" + buckets + ",\"bucketMs\":5000");
    }

    void quit() throws Exception {
        expectReply("bye", send("\"cmd\":\"quit\""));
        if (exitCode() != 0) {
            throw new AssertionError("結束代碼不是 0");
        }
    }

    int exitCode() throws Exception {
        return exit.get(10, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> log(String type) throws IOException {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String line : Files.readAllLines(runDir.resolve("loadgen.ndjson"))) {
            Map<String, Object> row = (Map<String, Object>) Json.parse(line);
            if (type.equals(row.get("type"))) {
                rows.add(row);
            }
        }
        return rows;
    }

    @Override
    public void close() throws Exception {
        input.close();
        exitCode();
    }
}
