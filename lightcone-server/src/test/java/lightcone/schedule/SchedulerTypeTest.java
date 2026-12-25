package lightcone.schedule;

import io.papermc.paper.configuration.serializer.EnumValueSerializer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler.SchedulerType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.spongepowered.configurate.CommentedConfigurationNode;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SchedulerTypeTest {

    @TempDir
    private Path dir;

    /** 和 paper-global.yml 相同：讀成列舉，再把列舉寫回檔案。 */
    @Test
    void keepsAffinityWhenTheFileIsSavedAgain() throws IOException {
        final Path file = Files.writeString(this.dir.resolve("paper-global.yml"), "threaded-regions:\n  scheduler: AFFINITY\n");
        final YamlConfigurationLoader loader = YamlConfigurationLoader.builder().path(file)
            .defaultOptions(options -> options.serializers(serializers -> serializers.register(new EnumValueSerializer()))).build();
        final CommentedConfigurationNode root = loader.load();
        final CommentedConfigurationNode node = root.node("threaded-regions", "scheduler");
        final SchedulerType type = node.get(SchedulerType.class);
        assertNotNull(type);
        assertEquals("AFFINITY", type.name());
        node.set(SchedulerType.class, type);
        loader.save(root);
        assertEquals("AFFINITY", loader.load().node("threaded-regions", "scheduler").getString());
    }

    @Test
    void everyTypeCanBeCreated() {
        for (final SchedulerType type : SchedulerType.values()) {
            assertDoesNotThrow(() -> new TickRegionScheduler(type, 1), type.name());
        }
    }
}
