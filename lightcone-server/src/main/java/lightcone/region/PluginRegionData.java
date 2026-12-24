package lightcone.region;

import com.mojang.logging.LogUtils;
import io.canvasmc.canvas.region.RegionTickData;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import lightcone.plugin.PluginLeftovers;
import org.bukkit.World;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Canvas 外掛 API 的區域資料：外掛在每個區域各放一份自己的物件，區域合併與分割時由外掛處理。
 *
 * <p>和伺服器自己的區域資料分開存放：外掛可能從別的執行緒讀取，也可能在合併或分割時丟出例外，都不可以影響區域。
 */
public final class PluginRegionData<T> implements RegionTickData.IRegionizedData<T> {

    private static final Logger LOGGER = LogUtils.getLogger();

    private final BiFunction<RegionTickData, World, T> supplier;
    private final IRegionizedCallback<T> callback;
    private final @Nullable String plugin;

    public PluginRegionData(final BiFunction<RegionTickData, World, T> supplier, final IRegionizedCallback<T> callback) {
        this(supplier, callback, PluginLeftovers.remember());
    }

    PluginRegionData(final BiFunction<RegionTickData, World, T> supplier, final IRegionizedCallback<T> callback, final @Nullable String plugin) {
        this.plugin = plugin;
        this.supplier = Objects.requireNonNull(supplier, "Supplier may not be null.");
        this.callback = Objects.requireNonNull(callback, "Regioniser callback may not be null.");
    }

    @Override
    public T createValue(final RegionTickData tickData) {
        return Objects.requireNonNull(this.supplier.apply(tickData, tickData.getWorld()), "Initial value supplier may not return null");
    }

    @Override
    public IRegionizedCallback<T> getCallback() {
        return this.callback;
    }

    private void merge(final Store from, final Store into, final long fromTickOffset) {
        final T old = from.peek(this);
        if (old == null) {
            return;
        }
        try {
            this.callback.merge(old, into.get(this), fromTickOffset);
        } catch (final Throwable thrown) {
            LOGGER.error("A plugin failed to merge its region data ({})", old.getClass().getName(), thrown);
        }
    }

    private void split(final Store from, final int chunkToRegionShift, final Long2ReferenceOpenHashMap<Store> into) {
        final T old = from.peek(this);
        if (old == null) {
            return;
        }
        try {
            final Long2ReferenceOpenHashMap<T> regionToData = new Long2ReferenceOpenHashMap<>(into.size());
            final ReferenceOpenHashSet<T> dataSet = new ReferenceOpenHashSet<>();
            for (final Long2ReferenceMap.Entry<Store> entry : into.long2ReferenceEntrySet()) {
                final T data = entry.getValue().get(this);
                regionToData.put(entry.getLongKey(), data);
                dataSet.add(data);
            }
            this.callback.split(old, chunkToRegionShift, regionToData, dataSet);
        } catch (final Throwable thrown) {
            LOGGER.error("A plugin failed to split its region data ({})", old.getClass().getName(), thrown);
        }
    }

    /** 一個區域裡所有外掛的資料。 */
    public static final class Store {

        private final RegionTickData owner;
        private final Map<PluginRegionData<?>, Cell<?>> cells = new ConcurrentHashMap<>(0);

        public Store(final RegionTickData owner) {
            this.owner = owner;
        }

        public boolean isEmpty() {
            return this.cells.isEmpty();
        }

        @SuppressWarnings("unchecked")
        public <T> T get(final PluginRegionData<T> key) {
            return ((Cell<T>)this.cells.computeIfAbsent(key, ignored -> new Cell<T>())).get(key, this.owner);
        }

        @SuppressWarnings("unchecked")
        private <T> @Nullable T peek(final PluginRegionData<T> key) {
            final Cell<T> cell = (Cell<T>)this.cells.get(key);
            return cell == null ? null : cell.value;
        }

        /** 外掛停用了。留著的話，它的類別會一直佔用記憶體，合併與分割時也會呼叫到已經停用的外掛。 */
        public void forget(final String plugin) {
            this.cells.keySet().removeIf(key -> plugin.equals(key.plugin));
        }

        public void mergeInto(final Store into, final long fromTickOffset) {
            for (final PluginRegionData<?> key : this.cells.keySet()) {
                key.merge(this, into, fromTickOffset);
            }
        }

        /** @param into 每個區段現在屬於哪個區域 */
        public void split(final int chunkToRegionShift, final Long2ReferenceOpenHashMap<Store> into) {
            for (final PluginRegionData<?> key : this.cells.keySet()) {
                key.split(this, chunkToRegionShift, into);
            }
        }
    }

    /** 建立資料時可能又要求另一種資料，所以不能在 {@link ConcurrentHashMap} 的計算途中建立。 */
    private static final class Cell<T> {

        private volatile @Nullable T value;

        private T get(final PluginRegionData<T> key, final RegionTickData owner) {
            T current = this.value;
            if (current == null) {
                synchronized (this) {
                    current = this.value;
                    if (current == null) {
                        this.value = current = key.createValue(owner);
                    }
                }
            }
            return current;
        }
    }
}
