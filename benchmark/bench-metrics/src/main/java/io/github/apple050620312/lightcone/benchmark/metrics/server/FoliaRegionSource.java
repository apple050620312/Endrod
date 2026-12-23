package io.github.apple050620312.lightcone.benchmark.metrics.server;

import io.github.apple050620312.lightcone.benchmark.metrics.RegionKeys;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSourceException;
import java.util.List;
import java.util.function.Consumer;

/**
 * 沿用 Folia region 結構的伺服器。Folia、Canvas 與目前的 LightCone 使用的成員相同，差別只有 {@link #kind()}。
 */
final class FoliaRegionSource implements RegionSource {

    private final String kind;
    /** 索引就是世界編號，和 {@code ready} 事件的 {@code worlds} 順序相同。 */
    private final Object[] regionizers;

    /** @param worlds {@code CraftWorld}；用 Object 是為了不依賴伺服器就能測試 */
    FoliaRegionSource(final String kind, final List<?> worlds) {
        this.kind = kind;
        this.regionizers = new Object[worlds.size()];
        try {
            for (int i = 0; i < this.regionizers.length; ++i) {
                final Object level = (Object) FoliaHandles.WORLD_HANDLE.invokeExact((Object) worlds.get(i));
                this.regionizers[i] = (Object) FoliaHandles.WORLD_REGIONIZER.invokeExact(level);
                if (this.regionizers[i] == null) {
                    throw new IllegalStateException("世界 " + i + " 沒有 regionizer");
                }
            }
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    @Override
    public String kind() {
        return this.kind;
    }

    @Override
    public long currentRegionKey() {
        try {
            final Object region = (Object) FoliaHandles.CURRENT_REGION.invokeExact();
            return region == null ? RegionKeys.NONE : this.key(region);
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    private long key(final Object region) throws Throwable {
        final Object regionizer = (Object) FoliaHandles.REGION_REGIONIZER.invokeExact(region);
        for (int i = 0; i < this.regionizers.length; ++i) {
            if (this.regionizers[i] == regionizer) {
                return RegionKeys.of(i, (long) FoliaHandles.REGION_ID.invokeExact(region));
            }
        }
        return RegionKeys.NONE;
    }

    @Override
    public void snapshot(final Visitor visitor) {
        final Consumer<Object> consumer = region -> {
            try {
                final Object data = (Object) FoliaHandles.REGION_DATA.invokeExact(region);
                final Object stats = (Object) FoliaHandles.REGION_STATS.invokeExact(data);
                visitor.visit(this.key(region), (long) FoliaHandles.CURRENT_TICK.invokeExact(data),
                    (int) FoliaHandles.PLAYER_COUNT.invokeExact(stats),
                    (int) FoliaHandles.ENTITY_COUNT.invokeExact(stats),
                    (int) FoliaHandles.CHUNK_COUNT.invokeExact(stats));
            } catch (final Throwable e) {
                throw failed(e);
            }
        };
        try {
            for (final Object regionizer : this.regionizers) {
                FoliaHandles.FOR_EACH_REGION.invokeExact(regionizer, consumer);
            }
        } catch (final Throwable e) {
            throw failed(e);
        }
    }

    private static RegionSourceException failed(final Throwable cause) {
        if (cause instanceof LinkageError missing) {
            throw missing; // 由 RegionSources 說明缺了哪個成員
        }
        return cause instanceof RegionSourceException known ? known
            : new RegionSourceException("讀取 region 失敗：" + cause, cause);
    }
}
