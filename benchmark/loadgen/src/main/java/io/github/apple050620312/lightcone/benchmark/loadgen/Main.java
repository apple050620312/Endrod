package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class Main {
    private static final int EVENT_LOOPS = 2;

    private Main() {}

    public static void main(String[] args) {
        // stdin 的讀取可能還卡在等待輸入，所以要主動結束
        System.exit(run(args, System.in, System.out, EventLoop.Timeouts.DEFAULT));
    }

    static int run(String[] args, InputStream in, OutputStream out, EventLoop.Timeouts timeouts) {
        PrintStream stdout = new PrintStream(out, false, StandardCharsets.UTF_8);
        Consumer<String> events = line -> {
            stdout.print(line + "\n");
            stdout.flush();
        };
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            return startupFailure(events, 0, "bad_request", e.getMessage());
        }
        Clock clock = new Clock(options.t0UnixMs());
        // 不覆寫既有的結果
        try (Writer log = Files.newBufferedWriter(options.runDir().resolve("loadgen.ndjson"),
            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            return serve(options, clock, in, events, log, timeouts);
        } catch (IOException e) {
            return startupFailure(events, clock.t(), "io_error", "無法使用 loadgen.ndjson：" + e.getClass().getSimpleName());
        }
    }

    private static int serve(Options options, Clock clock, InputStream in, Consumer<String> events, Writer log,
        EventLoop.Timeouts timeouts) throws IOException {
        Coordinator coordinator = new Coordinator(clock, events, log);
        List<EventLoop> loops = new ArrayList<>();
        for (int i = 0; i < EVENT_LOOPS; i++) {
            loops.add(new EventLoop(clock, options.port(), timeouts, coordinator));
        }
        List<Thread> threads = new ArrayList<>();
        for (EventLoop loop : loops) {
            threads.add(Thread.ofPlatform().daemon().name("loadgen-io-" + threads.size()).start(loop));
        }
        Thread.ofPlatform().daemon().name("loadgen-stdin").start(() -> readCommands(in, coordinator));
        int code = coordinator.run(loops, version());
        loops.forEach(EventLoop::stop);
        try {
            for (Thread thread : threads) {
                thread.join(2000);
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
        return code;
    }

    private static void readCommands(InputStream in, Coordinator coordinator) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                coordinator.line(line);
            }
        } catch (IOException e) {
            System.err.println("讀取 stdin 失敗：" + e);
        } finally {
            coordinator.inputClosed();
        }
    }

    private static int startupFailure(Consumer<String> events, long t, String code, String message) {
        events.accept(Coordinator.event(t, "fatal", "code", code,
            "message", Coordinator.limit(message, 500)));
        return Coordinator.EXIT_FATAL;
    }

    private static String version() {
        String version = Main.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }
}
