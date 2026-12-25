package lightcone.block;

import java.util.function.Supplier;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import org.jspecify.annotations.Nullable;

/**
 * 告示牌送給客戶端的更新資料。內容沒變時重用上一次的結果，每次仍交出一份複本。
 *
 * <p>文字、上蠟、讀檔與元件套用都會清掉快取。外掛資料不是空的時候不快取，
 * 因為外掛可以直接改那份資料而不標記方塊已變更。交出的標籤和重新存檔相同。
 */
public final class SignUpdateTags {

    private @Nullable CompoundTag cached;
    private HolderLookup.@Nullable Provider registries;
    private boolean allowOpFeatures;

    /** 目前的更新資料。呼叫端改這份複本，不會改到快取。 */
    public CompoundTag get(
        final HolderLookup.@Nullable Provider registries,
        final boolean allowOpFeatures,
        final boolean persistentDataEmpty,
        final Supplier<CompoundTag> build
    ) {
        if (!persistentDataEmpty) {
            this.cached = null;
            return build.get();
        }
        if (this.cached == null || this.registries != registries || this.allowOpFeatures != allowOpFeatures) {
            this.cached = build.get();
            this.registries = registries;
            this.allowOpFeatures = allowOpFeatures;
        }
        return this.cached.copy();
    }

    /** 告示牌內容變了，下次重新存檔。 */
    public void clear() {
        this.cached = null;
        this.registries = null;
    }
}
