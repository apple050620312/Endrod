package lightcone.compat;

import com.mojang.logging.LogUtils;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lightcone.config.LightConeConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.Logger;
import org.spigotmc.SpigotConfig;
import org.spigotmc.SpigotWorldConfig;

/** 從 CanvasMC 換過來的伺服器載入一個世界時，套用它存的視距，並說明那個世界的設定有哪些差別。 */
public final class CanvasWorld {

    private static final Logger LOGGER = LogUtils.getLogger();

    private CanvasWorld() {}

    /**
     * 在世界建構時、建立區塊系統之前呼叫。會直接改這個世界的 {@code config}。
     *
     * @param name 世界的識別名稱，也是 {@code spigot.yml} 用的名稱
     * @param folder 這個世界的資料夾
     * @param saved {@code level_overrides.dat} 裡的 {@code Canvas.Distance}
     */
    public static void load(final String name, final Path folder, final Optional<CompoundTag> saved, final SpigotWorldConfig config) {
        final LightConeConfig.Compat compat = LightConeConfig.get().compat;
        if (!compat.canvasConfig() || !compat.fromCanvas()) {
            return;
        }
        CanvasOptions.describeWorld(name, CanvasSettings.read(folder.resolve(CanvasOptions.WORLD_PATCH_FILE_NAME))).forEach(LOGGER::info);
        applyDistances(name, saved, config).forEach(LOGGER::info);
    }

    /** 重新讀取 {@code spigot.yml} 之後呼叫，把視距再套用一次。載入世界時說明過，這裡不再說。 */
    public static void reapply(final ServerLevel world) {
        applyDistances(world.dimension().identifier().toString(), world.serverLevelData.lightcone$canvasDistance, world.spigotConfig);
    }

    private static List<String> applyDistances(final String name, final Optional<CompoundTag> saved, final SpigotWorldConfig config) {
        final LightConeConfig.Compat compat = LightConeConfig.get().compat;
        if (!compat.canvasConfig() || !compat.fromCanvas() || !compat.canvasData()) {
            return List.of();
        }
        return applyDistances(name, saved.orElseGet(CompoundTag::new), SpigotConfig.config, Bukkit.getViewDistance(), Bukkit.getSimulationDistance(), config);
    }

    /**
     * {@code spigot.yml} 沒有指定時用 CanvasMC 存的；有指定時照 {@code spigot.yml}，CanvasMC 不看那個檔案。
     *
     * @param serverView {@code server.properties} 的視距，兩邊都沒有指定時使用
     * @return 要告訴使用者的說明，沒有差別時是空的
     */
    static List<String> applyDistances(final String name, final CompoundTag saved, final YamlConfiguration spigot, final int serverView, final int serverSimulation, final SpigotWorldConfig config) {
        final int savedView = saved.getIntOr("ViewDistance", -1);
        final int savedSimulation = saved.getIntOr("SimulationDistance", -1);
        final int canvasView = Math.clamp(savedView > 0 ? savedView : serverView, 3, 32); // 上下限和 SpigotWorldConfig 相同
        final int canvasSimulation = savedSimulation > 0 ? savedSimulation : serverSimulation;
        final List<String> applied = new ArrayList<>();
        final List<String> ignored = new ArrayList<>();
        if (config.viewDistance != canvasView) {
            if (isSet(spigot, name, "view-distance")) {
                ignored.add("視距 " + config.viewDistance + "（CanvasMC 是 " + canvasView + "）");
            } else {
                config.viewDistance = canvasView;
                applied.add("視距 " + canvasView);
            }
        }
        if (config.simulationDistance != canvasSimulation) {
            if (isSet(spigot, name, "simulation-distance")) {
                ignored.add("模擬距離 " + config.simulationDistance + "（CanvasMC 是 " + canvasSimulation + "）");
            } else {
                config.simulationDistance = canvasSimulation;
                applied.add("模擬距離 " + canvasSimulation);
            }
        }
        final List<String> lines = new ArrayList<>();
        if (!applied.isEmpty()) {
            lines.add("世界 " + name + " 照 CanvasMC 的設定：" + String.join("、", applied));
        }
        if (!ignored.isEmpty()) {
            lines.add("世界 " + name + " 照 spigot.yml 的設定，和 CanvasMC 不同：" + String.join("、", ignored));
        }
        return lines;
    }

    /** 判斷方式和 {@link SpigotWorldConfig} 相同：不是正數就代表沒有指定。 */
    private static boolean isSet(final YamlConfiguration spigot, final String name, final String key) {
        final Object value = spigot.get("world-settings." + name + "." + key, spigot.get("world-settings.default." + key));
        return value instanceof final Number number && number.intValue() > 0;
    }
}
