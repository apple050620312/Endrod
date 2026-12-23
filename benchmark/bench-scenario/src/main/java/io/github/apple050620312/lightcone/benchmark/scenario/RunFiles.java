package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

/** 寫入 run 目錄的檔案。 */
final class RunFiles {

    record TrackedMob(String uuid, String type, String site) {}

    private final Path runDir;
    private final String runId;

    RunFiles(final Path runDir, final String runId) {
        this.runDir = runDir;
        this.runId = runId;
    }

    /** 回傳寫入的行數。 */
    int appendRigs(final long t, final int step, final List<SiteCounter> sites) {
        final StringBuilder out = new StringBuilder();
        int lines = 0;
        for (final SiteCounter site : sites) {
            for (final SiteCounter.Reading r : site.readings()) {
                final JsonObject row = new JsonObject();
                row.addProperty("t", t);
                row.addProperty("step", step);
                row.addProperty("rigId", r.rigId());
                row.addProperty("kind", r.kind());
                row.addProperty("site", site.plan().site());
                row.addProperty("ticks", r.ticks());
                row.addProperty("count", r.count());
                row.addProperty("periodTicks", r.periodTicks());
                out.append(Json.ascii(row)).append('\n');
                ++lines;
            }
        }
        this.write(this.runDir.resolve("rigs.ndjson"), out.toString(), StandardOpenOption.APPEND);
        return lines;
    }

    void writeManifest(final long t, final Map<String, Integer> items, final List<TrackedMob> mobs) {
        final JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", 1);
        root.addProperty("runId", this.runId);
        root.addProperty("t", t);
        final JsonArray trackedItems = new JsonArray();
        items.forEach((item, count) -> {
            final JsonObject row = new JsonObject();
            row.addProperty("item", item);
            row.addProperty("count", count);
            trackedItems.add(row);
        });
        root.add("trackedItems", trackedItems);
        final JsonArray trackedEntities = new JsonArray();
        for (final TrackedMob mob : mobs) {
            final JsonObject row = new JsonObject();
            row.addProperty("uuid", mob.uuid());
            row.addProperty("type", mob.type());
            row.addProperty("site", mob.site());
            trackedEntities.add(row);
        }
        root.add("trackedEntities", trackedEntities);
        final Path temp = this.runDir.resolve("manifest.json.tmp");
        this.write(temp, Json.ascii(root) + "\n", StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.move(temp, this.runDir.resolve("manifest.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException e) {
            throw failed("manifest.json", e);
        }
    }

    private void write(final Path path, final String text, final StandardOpenOption mode) {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, mode)) {
            final ByteBuffer buffer = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        } catch (final IOException e) {
            throw failed(path.getFileName().toString(), e);
        }
    }

    /** 訊息不放完整路徑，避免把本機資料夾名稱寫進結果。 */
    private static BenchException failed(final String name, final IOException e) {
        return new BenchException(ErrorCode.IO_ERROR, "寫不進 " + name + "：" + e.getClass().getSimpleName(), false, e);
    }
}
