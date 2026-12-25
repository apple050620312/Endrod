package lightcone.compat;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * CanvasMC 的一個設定檔。只讀取，不會建立、改寫或刪除，換回 CanvasMC 時檔案和原本一樣。
 *
 * <p>檔案不存在或讀不懂時，所有項目都當成沒有設定。
 */
public final class CanvasSettings {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String FILE_NAME = "canvas-server.yml";
    public static final CanvasSettings NONE = new CanvasSettings(null, null);

    private final @Nullable YamlConfiguration yaml;

    private final @Nullable Broken broken;

    /**
     * @param text 檔案的原文，連檔案都讀不到時是空的
     */
    private record Broken(Path file, String text, String reason) {}

    private CanvasSettings(final @Nullable YamlConfiguration yaml, final @Nullable Broken broken) {
        this.yaml = yaml;
        this.broken = broken;
    }

    public static CanvasSettings read(final Path file) {
        final CanvasSettings settings = open(file);
        settings.warnIfBroken();
        return settings;
    }

    /** 和 {@link #read} 相同，但讀不懂時先不說。 */
    public static CanvasSettings open(final Path file) {
        if (Files.notExists(file)) {
            return NONE;
        }
        String text = "";
        try {
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8); // 註解的編碼不對時，其他內容仍然有效
            final YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            return new CanvasSettings(yaml, null);
        } catch (final IOException | InvalidConfigurationException | RuntimeException ex) {
            return new CanvasSettings(null, new Broken(file, text, ex.toString()));
        }
    }

    public void warnIfBroken() {
        if (this.broken != null) {
            LOGGER.warn("讀不懂 {}，這次不採用裡面的設定，也不會改動它：{}", this.broken.file(), this.broken.reason());
        }
    }

    /** 格式有問題時是檔案的原文，否則是 null。 */
    @Nullable String brokenText() {
        return this.broken == null ? null : this.broken.text();
    }

    /** 檔案存在而且讀得懂。 */
    public boolean present() {
        return this.yaml != null;
    }

    /** 檔案裡有寫的每一項，依檔案的順序。鍵是用句點連起來的完整路徑。 */
    Map<String, Object> values() {
        final Map<String, Object> values = new LinkedHashMap<>();
        if (this.yaml != null) {
            for (final String key : this.yaml.getKeys(true)) {
                if (!this.yaml.isConfigurationSection(key)) {
                    values.put(key, this.yaml.get(key));
                }
            }
        }
        return values;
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
