package lightcone.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lightcone.region.CompactRegions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void usesTheSmallestSafeBufferByDefault() throws IOException {
        LightConeConfig.load(this.write(""));
        assertEquals(1, CompactRegions.bufferSections());
        assertEquals(1, CompactRegions.splitRadius());
    }

    @Test
    void raisesBuffersTooSmallForChunkLoading() throws IOException {
        this.checkBuffers(true, new int[][] {{1, 1, 1}, {1, 4, 4}, {0, 1, 2}, {0, 2, 2}, {3, 1, 1}});
    }

    @Test
    void keepsLargerBuffersWhenBordersIncludeAMargin() throws IOException {
        this.checkBuffers(false, new int[][] {{1, 1, 3}, {1, 4, 4}, {0, 2, 5}, {3, 1, 1}});
    }

    @Test
    void splitsAtTheMergeRadiusUnlessDisabled() throws IOException {
        LightConeConfig.load(this.write("regions:\n  buffer-sections: 4\n"));
        assertEquals(1, CompactRegions.splitRadius());
        LightConeConfig.load(this.write("regions:\n  buffer-sections: 4\n  early-split: false\n"));
        assertEquals(4, CompactRegions.splitRadius());
    }

    @Test
    void behavesLikePaperUnlessTurnedOff() throws IOException {
        LightConeConfig.load(this.write(""));
        assertTrue(LightConeConfig.get().regions.earlyChunkTasks());
        assertTrue(LightConeConfig.get().travel.paperRespawn());
        LightConeConfig.load(this.write("regions:\n  early-chunk-tasks: false\ntravel:\n  paper-respawn: false\n"));
        assertFalse(LightConeConfig.get().regions.earlyChunkTasks());
        assertFalse(LightConeConfig.get().travel.paperRespawn());
    }

    /** @param examples 每列是 section 大小、設定的緩衝、實際使用的緩衝 */
    private void checkBuffers(final boolean precise, final int[][] examples) throws IOException {
        for (final int[] example : examples) {
            LightConeConfig.load(this.write("regions:\n  precise-borders: " + precise + "\n  section-exponent: " + example[0] + "\n  buffer-sections: " + example[1] + "\n"));
            assertEquals(example[2], CompactRegions.bufferSections());
        }
    }

    private Path write(final String yaml) throws IOException {
        return Files.writeString(this.dir.resolve("lightcone.yml"), yaml);
    }
}
