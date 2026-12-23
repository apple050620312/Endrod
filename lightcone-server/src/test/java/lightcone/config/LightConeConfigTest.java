package lightcone.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lightcone.region.CompactRegions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LightConeConfigTest {

    @TempDir
    private Path dir;

    @AfterEach
    void restoreDefaults() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    @Test
    void addsMissingKeysAndKeepsExistingValues() throws IOException {
        final Path file = this.write("handoff:\n  chunk-loads-per-entity: 3\n");
        LightConeConfig.load(file);
        assertEquals(new LightConeConfig.Handoff(true, 3, 64, 1024), LightConeConfig.get().handoff);
        assertTrue(Files.readString(file).contains("max-chunks-per-move: 1024"));
    }

    @Test
    void raisesBuffersTooSmallForCollisions() throws IOException {
        for (final int[] example : new int[][] {{1, 1, 3}, {1, 4, 4}, {0, 2, 5}, {3, 1, 1}}) {
            LightConeConfig.load(this.write("regions:\n  section-exponent: " + example[0] + "\n  buffer-sections: " + example[1] + "\n"));
            assertEquals(example[2], CompactRegions.bufferSections());
        }
    }

    private Path write(final String yaml) throws IOException {
        return Files.writeString(this.dir.resolve("lightcone.yml"), yaml);
    }
}
