package lightcone.config;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldSettingsTest {

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void writesEveryKeyOnce() throws IOException {
        final Path file = this.load("");
        final String written = Files.readString(file);
        assertTrue(written.contains("world-settings:"));
        assertEquals(1, written.split("\n    locator-bar: true", -1).length - 1);
        final String again = Files.readString(this.load(written));
        assertEquals(written, again);
    }

    @Test
    void eachKeyControlsItsOwnField() throws IllegalAccessException {
        final java.util.List<String> keys = new java.util.ArrayList<>();
        new WorldSettings((key, fallback, comment) -> {
            keys.add(key);
            return fallback;
        });
        assertEquals(keys.size(), new java.util.HashSet<>(keys).size());
        assertEquals(WorldSettings.class.getFields().length, keys.size());
        for (final String off : keys) {
            final WorldSettings settings = new WorldSettings((key, fallback, comment) -> !key.equals(off));
            int disabled = 0;
            for (final Field field : WorldSettings.class.getFields()) {
                if (!field.getBoolean(settings)) {
                    ++disabled;
                }
            }
            assertEquals(1, disabled, off);
        }
    }

    @Test
    void worldsOverrideTheDefaults() throws IOException {
        this.load("""
            world-settings:
              default:
                locator-bar: false
              minecraft:the_nether:
                locator-bar: true
              world_the_nether:
                locator-bar: false
                end-credits: false
              my.world:
                end-credits: false
            """);
        final LightConeConfig config = LightConeConfig.get();
        assertFalse(config.world("minecraft:overworld", "world").locatorBar);
        assertTrue(config.world("minecraft:overworld", "world").endCredits);
        assertTrue(config.world("minecraft:the_nether", "world_the_nether").locatorBar);
        assertFalse(config.world("minecraft:the_nether", "world_the_nether").endCredits);
        assertFalse(config.world("minecraft:other", "my.world").endCredits);
    }

    @Test
    void rejectsValuesThatAreNotBooleans() {
        assertThrows(IllegalStateException.class, () -> this.load("world-settings:\n  default:\n    locator-bar: maybe\n"));
        assertThrows(IllegalStateException.class, () -> this.load("world-settings:\n  minecraft:the_end:\n    locator-bar: 1\n"));
    }

    @Test
    void acceptsAWorldWithoutItems() throws IOException {
        this.load("world-settings:\n  minecraft:the_nether:\n");
        assertTrue(LightConeConfig.get().world("minecraft:the_nether").locatorBar);
    }

    @Test
    void keepsOverridesInTheFile() throws IOException {
        final Path file = this.load("world-settings:\n  minecraft:the_end:\n    end-credits: false\n");
        assertTrue(Files.readString(file).contains("  minecraft:the_end:\n    end-credits: false"));
    }

    private Path load(final String yaml) throws IOException {
        final Path file = Files.writeString(this.dir.resolve("lightcone.yml"), yaml);
        LightConeConfig.load(file);
        return file;
    }
}
