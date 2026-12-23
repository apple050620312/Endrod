package io.github.apple050620312.lightcone.benchmark.metrics;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** {@code scenario.json} 裡這個外掛需要的部分。 */
record ScenarioFile(int steps, int buckets) {

    static ScenarioFile load(final Path runDirectory) throws IOException {
        final Path file = runDirectory.resolve("scenario.json");
        try {
            final JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            if (root.get("schemaVersion").getAsInt() != 1) {
                throw new IOException("不支援的 schemaVersion：" + root.get("schemaVersion"));
            }
            final JsonObject timing = root.getAsJsonObject("timing");
            return new ScenarioFile(root.getAsJsonArray("steps").size(),
                timing.get("measureSeconds").getAsInt() / timing.get("bucketSeconds").getAsInt());
        } catch (final JsonParseException | IllegalStateException | ClassCastException | NullPointerException
                       | NumberFormatException | ArithmeticException e) {
            throw new IOException("scenario.json 的內容不合格：" + e, e);
        }
    }
}
