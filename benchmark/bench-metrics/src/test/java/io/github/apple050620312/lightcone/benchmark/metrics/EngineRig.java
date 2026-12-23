package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/** 用虛擬時鐘手動推進的 {@link MetricsEngine}。只有寫檔使用真的執行緒。 */
final class EngineRig implements EventSink {

    final VirtualTime time = new VirtualTime();
    final FakeRegions regions = new FakeRegions();
    final PlayerRegistry registry = new PlayerRegistry();
    final TickLog log;
    final MetricsEngine engine;
    final List<JsonObject> events = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();

    EngineRig(final Path directory, final TickLog log) {
        this.log = log;
        this.engine = new MetricsEngine(this.time.clock(), directory, "0.1.0", this.registry, log, this);
    }

    static void scenario(final Path directory, final int steps, final int buckets) throws IOException {
        Files.writeString(directory.resolve("scenario.json"), "{\"schemaVersion\":1,\"steps\":["
            + String.join(",", java.util.Collections.nCopies(steps, "{}")) + "],\"timing\":{\"measureSeconds\":"
            + buckets * 5 + ",\"bucketSeconds\":5}}");
    }

    @Override
    public void event(final String json) {
        this.events.add(JsonParser.parseString(json).getAsJsonObject());
    }

    @Override
    public void warn(final String message) {
        this.warnings.add(message);
    }

    void ready() {
        this.engine.ready(this.regions, List.of("minecraft:overworld"));
        this.engine.advance();
    }

    void command(final String json) {
        this.engine.submit(new String[] {json});
        this.engine.advance();
    }

    /** 走過途中每一個到期時間，最後停在指定的時間。 */
    void runTo(final long millis) {
        final long target = VirtualTime.ORIGIN + millis * 1_000_000L;
        for (long due = this.engine.advance(); due - target < 0L; due = this.engine.advance()) {
            this.time.setNanos(Math.max(due, this.time.getAsLong() + 1L));
        }
        this.time.setNanos(target);
        this.engine.advance();
    }

    JsonObject last() {
        return this.events.getLast();
    }

    /** 虛擬時間不動，等寫檔執行緒完成。 */
    JsonObject await(final String event) {
        final long end = System.nanoTime() + 10_000_000_000L;
        while (this.events.isEmpty() || !this.last().get("event").getAsString().equals(event)) {
            assertTrue(System.nanoTime() - end < 0L, "等不到 " + event + "，目前收到 " + this.events);
            LockSupport.parkNanos(1_000_000L);
            this.engine.advance();
        }
        return this.last();
    }
}
