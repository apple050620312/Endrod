package io.github.apple050620312.lightcone.benchmark.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MetricsEngineTest {

    private static final long REGION = RegionKeys.of(0, 1L);
    private static final String WATCH = "{\"seq\":1,\"cmd\":\"watch\",\"step\":0,\"windowSeconds\":5}";
    private static final String MEASURE =
        "{\"seq\":2,\"cmd\":\"measure\",\"step\":0,\"measureStartT\":20000,\"buckets\":2,\"bucketMs\":5000}";

    @TempDir
    Path directory;
    private EngineRig rig;

    @BeforeEach
    void setUp() throws IOException {
        EngineRig.scenario(this.directory, 2, 2);
        this.rig = new EngineRig(this.directory, new TickLog(64));
        this.rig.regions.add(REGION);
    }

    private void expect(final String event, final String field, final String value) {
        final JsonObject last = this.rig.last();
        assertEquals(event, last.get("event").getAsString(), last.toString());
        assertEquals(value, last.get(field).getAsString(), last.toString());
    }

    @Test
    void fullProtocol() throws IOException {
        this.rig.ready();
        this.expect("ready", "regionSource", "folia");
        this.rig.runTo(1000L);
        this.rig.command(WATCH);
        this.expect("watching", "seq", "1");
        this.rig.runTo(11_100L);
        assertEquals(1, this.rig.last().get("window").getAsInt());
        assertTrue(this.rig.last().get("msptMedianMax").isJsonNull());
        this.rig.command(MEASURE);
        this.expect("measuring", "seq", "2");
        this.rig.runTo(30_100L);
        final JsonObject measured = this.rig.await("measured");
        assertEquals("{\"players\":0,\"regions\":2}", measured.get("lines").toString());
        assertEquals(2, Files.readAllLines(this.directory.resolve("regions.ndjson")).size());
        this.rig.command("{\"seq\":3,\"cmd\":\"watch\",\"step\":1,\"windowSeconds\":5}");
        this.expect("watching", "step", "1");
        this.rig.command("{\"seq\":4,\"cmd\":\"close\"}");
        assertEquals(4, this.rig.await("closed").get("seq").getAsInt());
        assertEquals(MetricsEngine.State.CLOSED, this.rig.engine.state());
    }

    /** 偶數個樣本時取 nearest-rank 的 P50，不取中間兩個的平均；沒有玩家的 region 不列入。 */
    @Test
    void sampleReportsTheWorstMedianAmongRegionsWithPlayers() {
        this.rig.regions.add(REGION).players = 1;
        this.rig.regions.add(REGION + 1L);
        this.rig.ready();
        this.rig.command(WATCH);
        this.rig.runTo(1000L);
        for (final long millis : new long[] {40L, 10L, 30L, 20L}) {
            this.rig.log.record(REGION, this.rig.time.getAsLong(), millis * 1_000_000L);
            this.rig.log.record(REGION + 1L, this.rig.time.getAsLong(), 900_000_000L);
        }
        this.rig.regions.add(REGION).tick += 4L;
        this.rig.regions.add(REGION + 1L).tick += 4L;
        this.rig.runTo(5_100L);
        this.expect("sample", "msptMedianMax", "20.0");
    }

    @Test
    void rejectsCommandsWithoutChangingState() {
        this.rig.ready();
        this.rig.command(MEASURE.replace("\"seq\":2", "\"seq\":1"));
        this.expect("error", "code", "bad_state");
        this.rig.command("{\"seq\":2,bad");
        this.expect("error", "code", "bad_request");
        this.expect("error", "seq", "2");
        this.rig.command(WATCH);
        this.expect("error", "code", "bad_request"); // seq 沒有增加
        this.rig.command("{\"seq\":3,\"cmd\":\"watch\",\"step\":2,\"windowSeconds\":5}");
        this.expect("error", "code", "scenario_mismatch");
        this.rig.command("{\"seq\":4,\"cmd\":\"watch\",\"step\":0,\"windowSeconds\":5}");
        this.expect("watching", "seq", "4");
        this.rig.command(MEASURE.replace("\"seq\":2", "\"seq\":5").replace("\"buckets\":2", "\"buckets\":3"));
        this.expect("error", "code", "scenario_mismatch");
        this.rig.runTo(19_600L);
        this.rig.command(MEASURE.replace("\"seq\":2", "\"seq\":6"));
        this.expect("error", "code", "start_in_past");
        assertTrue(this.rig.last().get("recoverable").getAsBoolean());
        assertEquals(MetricsEngine.State.WATCHING, this.rig.engine.state());
    }

    @Test
    void closeAbortsMeasurement() {
        this.rig.ready();
        this.rig.command(WATCH);
        this.rig.command(MEASURE);
        this.rig.command("{\"seq\":3,\"cmd\":\"watch\",\"step\":1,\"windowSeconds\":5}");
        this.expect("error", "code", "busy");
        this.rig.runTo(23_000L);
        this.rig.command("{\"seq\":4,\"cmd\":\"close\"}");
        this.rig.await("closed");
        final JsonObject aborted = this.rig.events.get(this.rig.events.size() - 2);
        assertEquals("aborted", aborted.get("code").getAsString());
        assertEquals(2, aborted.get("seq").getAsInt());
    }

    @Test
    void fullTickBufferFailsTheMeasurement() {
        this.rig.ready();
        this.rig.command(WATCH);
        this.rig.command(MEASURE);
        this.rig.runTo(20_100L);
        for (int i = 0; i < 65; ++i) {
            this.rig.log.record(REGION, this.rig.time.getAsLong(), 1L);
        }
        this.rig.runTo(25_100L);
        this.expect("error", "code", "internal");
        assertFalse(this.rig.last().get("recoverable").getAsBoolean());
        assertEquals(MetricsEngine.State.FAILED, this.rig.engine.state());
    }

    @Test
    void regionFailuresAreNeverSilent() {
        this.rig.ready();
        this.rig.command(WATCH);
        this.rig.regions.failure = new RegionSourceException("壞了", null);
        this.rig.runTo(1000L);
        this.expect("fatal", "code", "region_source_failed");
    }

    @Test
    void unattributedTickFailsTheWindow() {
        this.rig.ready();
        this.rig.command(WATCH);
        this.rig.log.recordUnattributed();
        this.rig.runTo(5100L);
        this.expect("fatal", "code", "region_source_failed");
    }

    @Test
    void existingOutputIsNotOverwritten() throws IOException {
        Files.writeString(this.directory.resolve("regions.ndjson"), "old\n");
        this.rig.ready();
        this.expect("fatal", "code", "io_error");
        assertEquals("old\n", Files.readString(this.directory.resolve("regions.ndjson")));
    }

    @Test
    void missingScenario() throws IOException {
        Files.delete(this.directory.resolve("scenario.json"));
        this.rig.ready();
        this.expect("fatal", "code", "scenario_mismatch");
    }

    @Test
    void writerQueueIsBounded() throws IOException {
        final RowWriter writer = new RowWriter(this.directory, 1); // 不啟動執行緒，模擬磁碟卡住
        final RowWriter.Batch batch = new RowWriter.Batch(0L, 0, 0, new WindowResult(0L, List.of(), List.of(), 0L, 0L, null));
        assertTrue(writer.offer(batch));
        assertFalse(writer.offer(batch));
        assertThrows(ExecutionException.class, () -> writer.sync(false).get());
        writer.start();
        while (!writer.offer(batch)) {
            Thread.onSpinWait();
        }
    }
}
