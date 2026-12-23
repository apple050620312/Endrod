package io.github.apple050620312.lightcone.benchmark.metrics;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;

/** 在自己的執行緒寫 {@code players.ndjson} 與 {@code regions.ndjson}。佇列有上限，滿了就回報失敗。 */
final class RowWriter {

    static final int DEFAULT_CAPACITY = 24;

    private static final int NANO_DIGITS = 9;
    private static final int NANO_TO_MILLI_DIGITS = 6;

    private sealed interface Task permits Batch, Sync {
    }

    /** 一格的所有資料。 */
    record Batch(long t, int step, int bucket, WindowResult result) implements Task {
    }

    private record Sync(boolean close, CompletableFuture<Void> done) implements Task {
    }

    private final BlockingQueue<Task> queue;
    private final FileChannel players;
    private final FileChannel regions;
    private final Thread thread;
    private volatile IOException failure;

    /** 檔案已經存在時失敗，避免混入另一次啟動的資料。 */
    RowWriter(final Path directory, final int capacity) throws IOException {
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.players = open(directory.resolve("players.ndjson"));
        try {
            this.regions = open(directory.resolve("regions.ndjson"));
        } catch (final IOException e) {
            this.players.close();
            throw e;
        }
        this.thread = new Thread(this::run, "bench-metrics-writer");
        this.thread.setDaemon(true);
    }

    private static FileChannel open(final Path file) throws IOException {
        return FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    void start() {
        this.thread.start();
    }

    /** 不等待。佇列滿了回傳 {@code false}。 */
    boolean offer(final Batch batch) {
        return this.queue.offer(batch);
    }

    /** 之前交出的資料都寫進磁碟後完成。佇列滿了就立刻失敗。 */
    CompletableFuture<Void> sync(final boolean close) {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        if (!this.queue.offer(new Sync(close, done))) {
            done.completeExceptionally(new IOException("寫出佇列已滿"));
        }
        return done;
    }

    IOException failure() {
        return this.failure;
    }

    private void run() {
        while (true) {
            final Task task;
            try {
                task = this.queue.take();
            } catch (final InterruptedException e) {
                return;
            }
            switch (task) {
                case Batch batch -> this.write(batch);
                case Sync sync -> {
                    this.flush(sync.close());
                    if (this.failure == null) {
                        sync.done().complete(null);
                    } else {
                        sync.done().completeExceptionally(this.failure);
                    }
                    if (sync.close()) {
                        return;
                    }
                }
            }
        }
    }

    private void write(final Batch batch) {
        if (this.failure != null) {
            return;
        }
        try {
            final StringBuilder out = new StringBuilder(4096);
            for (final PlayerRow row : batch.result().players()) {
                append(out, batch, row);
            }
            writeFully(this.players, out);
            out.setLength(0);
            for (final RegionRow row : batch.result().regions()) {
                append(out, batch, row);
            }
            writeFully(this.regions, out);
        } catch (final IOException e) {
            this.failure = e;
        }
    }

    private void flush(final boolean close) {
        try (FileChannel first = close ? this.players : null; FileChannel second = close ? this.regions : null) {
            this.players.force(true);
            this.regions.force(true);
        } catch (final IOException e) {
            if (this.failure == null) {
                this.failure = e;
            }
        }
    }

    private static void writeFully(final FileChannel channel, final StringBuilder text) throws IOException {
        final ByteBuffer buffer = ByteBuffer.wrap(text.toString().getBytes(StandardCharsets.US_ASCII));
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
    }

    private static JsonText line(final StringBuilder out, final Batch batch) {
        return new JsonText(out).number("t", batch.t()).number("step", batch.step()).number("bucket", batch.bucket());
    }

    static void append(final StringBuilder out, final Batch batch, final PlayerRow row) {
        final JsonText json = line(out, batch).string("player", row.player()).number("ticks", row.ticks());
        JsonText.decimal(json.name("seconds"), row.nanos(), NANO_DIGITS);
        json.string("regionId", RegionKeys.format(row.regionKey()))
            .number("regionChanges", row.regionChanges())
            .number("x", (long) Math.floor(row.x()))
            .number("z", (long) Math.floor(row.z()))
            .end().append('\n');
    }

    static void append(final StringBuilder out, final Batch batch, final RegionRow row) {
        final JsonText json = line(out, batch).string("regionId", RegionKeys.format(row.regionKey()))
            .number("ticks", row.ticks());
        JsonText.decimal(json.name("seconds"), row.nanos(), NANO_DIGITS);
        json.number("players", row.players()).number("entities", row.entities()).number("chunks", row.chunks());
        final long[] sorted = row.sortedSamples();
        for (final Percentile percentile : Percentile.values()) {
            final StringBuilder target = json.name(percentile.field);
            if (sorted.length == 0) {
                target.append("null");
            } else {
                JsonText.decimal(target, RegionRow.percentile(sorted, percentile.percent), NANO_TO_MILLI_DIGITS);
            }
        }
        final StringBuilder samples = json.name("msptSamples").append('[');
        for (int i = 0; i < row.samples().length; ++i) {
            if (i > 0) {
                samples.append(',');
            }
            JsonText.decimal(samples, row.samples()[i], NANO_TO_MILLI_DIGITS);
        }
        samples.append(']');
        json.raw("util", String.valueOf(row.util())).bool("isNew", row.isNew()).bool("isGone", row.isGone())
            .end().append('\n');
    }

    private enum Percentile {
        P50("msptP50", 50), P95("msptP95", 95), MAX("msptMax", 100);

        private final String field;
        private final int percent;

        Percentile(final String field, final int percent) {
            this.field = field;
            this.percent = percent;
        }
    }
}
