package lightcone.compat;

import com.mojang.serialization.Dynamic;
import com.mojang.serialization.MapCodec;
import java.util.Optional;
import lightcone.config.LightConeConfig;
import net.minecraft.nbt.CompoundTag;

/**
 * CanvasMC 存在每個世界 {@code level_overrides.dat} 裡的視距設定。存檔時原樣留著，由 {@link CanvasWorld} 套用。
 *
 * <p>CanvasMC 把它當成必填，少了就整份讀不出來，會把世界當成新的，重新選出生點與難度。
 */
public final class CanvasDistance {

    private static final String KEY = "Canvas.Distance";
    /** 格式不對時當作沒有，不可以影響同一份檔案的其他內容。 */
    public static final MapCodec<Optional<CompoundTag>> CODEC = CompoundTag.CODEC.lenientOptionalFieldOf(KEY);

    private CanvasDistance() {}

    /** 舊版的世界放在 {@code level.dat}。 */
    public static Optional<CompoundTag> fromLevelFile(final Dynamic<?> levelData) {
        return levelData.get(KEY).read(CompoundTag.CODEC).result();
    }

    /** 從 CanvasMC 換過來的伺服器上，新建的世界和已經少了這一欄的世界都補上空的。 */
    public static Optional<CompoundTag> toWrite(final Optional<CompoundTag> read) {
        final LightConeConfig.Compat config = LightConeConfig.get().compat;
        if (!config.canvasData()) {
            return Optional.empty();
        }
        return read.isPresent() || !config.fromCanvas() ? read : Optional.of(new CompoundTag());
    }
}
