package io.github.apple050620312.lightcone.benchmark.scenario;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class Fixtures {

    static final Path CONTRACT = Path.of(System.getProperty("bench.contractDir"));

    private Fixtures() {}

    static JsonObject read(final Path path) {
        try {
            return Json.parseObject(Files.readString(path));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 預設情境套用一個 variant，格式和 runner 寫出的 scenario.json 相同。 */
    static JsonObject resolved(final String id, final int variant) {
        final JsonObject root = read(CONTRACT.resolve("scenarios/" + id + ".default.json"));
        root.getAsJsonArray("variants").get(variant).getAsJsonObject().entrySet()
            .forEach(e -> root.getAsJsonObject("params").add(e.getKey(), e.getValue()));
        final JsonArray variants = new JsonArray();
        variants.add(new JsonObject());
        root.add("variants", variants);
        return root;
    }

    static Scenario scenario(final String id, final int variant) {
        return Scenario.parse(resolved(id, variant).toString());
    }

    static JsonObject params(final JsonObject scenario) {
        return scenario.getAsJsonObject("params");
    }
}
