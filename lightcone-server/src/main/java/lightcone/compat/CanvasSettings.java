package lightcone.compat;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * CanvasMC 的 {@code config/canvas-server.yml}。只讀取，不會建立、改寫或刪除，換回 CanvasMC 時檔案和原本一樣。
 *
 * <p>檔案不存在或讀不懂時，所有項目都當成沒有設定。
 */
public final class CanvasSettings {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String FILE_NAME = "canvas-server.yml";
    public static final CanvasSettings NONE = new CanvasSettings(null);

    private final @Nullable YamlConfiguration yaml;

    private CanvasSettings(final @Nullable YamlConfiguration yaml) {
        this.yaml = yaml;
    }

    public static CanvasSettings read(final Path file) {
        if (Files.notExists(file)) {
            return NONE;
        }
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file));
        } catch (final IOException | InvalidConfigurationException | RuntimeException ex) {
            LOGGER.warn("讀不懂 {}，這次當作沒有這個檔案，也不會改動它：{}", file, ex.toString());
            return NONE;
        }
        return new CanvasSettings(yaml);
    }

    /**
     * @param canvasDefault 檔案裡沒有這一項時，CanvasMC 使用的值
     * @return 沒有檔案，或值不是 true、false 時是 null
     */
    public @Nullable Boolean bool(final String key, final boolean canvasDefault) {
        if (this.yaml == null) {
            return null;
        }
        final Object value = this.yaml.get(key, canvasDefault);
        if (value instanceof final Boolean bool) {
            return bool;
        }
        LOGGER.warn("{} 的 {} 必須是 true 或 false，目前是 {}，這次不採用", FILE_NAME, key, value);
        return null;
    }
}
