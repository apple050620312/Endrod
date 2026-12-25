package lightcone.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.spigotmc.SpigotWorldConfig;
import sun.misc.Unsafe;

/** {@code server.properties} 是視距 10、模擬距離 8。 */
class CanvasWorldTest {

    private static final String WORLD = "minecraft:the_nether";
    private static final String DEFAULT = "world-settings:\n  default:\n    view-distance: default\n    simulation-distance: default\n";

    private SpigotWorldConfig config;

    @BeforeEach
    void create() throws ReflectiveOperationException {
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        this.config = (SpigotWorldConfig)((Unsafe)field.get(null)).allocateInstance(SpigotWorldConfig.class);
    }

    @Test
    void appliesTheSavedDistances() throws InvalidConfigurationException {
        assertEquals(List.of("世界 " + WORLD + " 照 CanvasMC 的設定：視距 6、模擬距離 4"), this.apply(DEFAULT, saved(6, 4), 10, 8));
        this.assertDistances(6, 4);
        assertEquals(List.of("世界 " + WORLD + " 照 CanvasMC 的設定：模擬距離 4"), this.apply(DEFAULT, saved(-1, 4), 10, 8));
        this.assertDistances(10, 4);
    }

    @Test
    void saysNothingWithoutDifferences() throws InvalidConfigurationException {
        for (final CompoundTag saved : new CompoundTag[] {new CompoundTag(), saved(-1, -1), saved(0, 0), saved(10, 8)}) {
            assertEquals(List.of(), this.apply(DEFAULT, saved, 10, 8));
            this.assertDistances(10, 8);
        }
    }

    @Test
    void staysInsideTheLimits() throws InvalidConfigurationException {
        this.apply(DEFAULT, saved(2, 2), 10, 8);
        this.assertDistances(3, 2);
        this.apply(DEFAULT, saved(64, 8), 10, 8);
        this.assertDistances(32, 8);
    }

    @Test
    void numbersInSpigotWin() throws InvalidConfigurationException {
        final String world = DEFAULT + "  '" + WORLD + "':\n    view-distance: 5\n";
        assertEquals(List.of(
            "世界 " + WORLD + " 照 CanvasMC 的設定：模擬距離 4",
            "世界 " + WORLD + " 照 spigot.yml 的設定，和 CanvasMC 不同：視距 5（CanvasMC 是 6）"
        ), this.apply(world, saved(6, 4), 5, 8));
        this.assertDistances(5, 4);
        assertEquals(List.of("世界 " + WORLD + " 照 spigot.yml 的設定，和 CanvasMC 不同：視距 5（CanvasMC 是 10）"), this.apply(world, new CompoundTag(), 5, 8));
        assertEquals(List.of(), this.apply(world, saved(5, -1), 5, 8));
        final String everywhere = DEFAULT.replace("view-distance: default", "view-distance: 7");
        this.apply(everywhere, saved(6, -1), 7, 8);
        this.assertDistances(7, 8);
        this.apply(everywhere + "  '" + WORLD + "':\n    view-distance: default\n", saved(6, -1), 10, 8);
        this.assertDistances(6, 8);
    }

    /** @param view SpigotWorldConfig 自己算出來的視距 */
    private List<String> apply(final String spigot, final CompoundTag saved, final int view, final int simulation) throws InvalidConfigurationException {
        final YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(spigot);
        this.config.viewDistance = view;
        this.config.simulationDistance = simulation;
        return CanvasWorld.applyDistances(WORLD, saved, yaml, 10, 8, this.config);
    }

    private void assertDistances(final int view, final int simulation) {
        assertEquals(view, this.config.viewDistance);
        assertEquals(simulation, this.config.simulationDistance);
    }

    private static CompoundTag saved(final int view, final int simulation) {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("ViewDistance", view);
        tag.putInt("SimulationDistance", simulation);
        return tag;
    }
}
