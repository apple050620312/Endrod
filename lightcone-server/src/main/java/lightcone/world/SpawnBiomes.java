package lightcone.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import org.jspecify.annotations.Nullable;

/**
 * 自然生怪用的生態域設定。每個 tick 清點生物時，同一格或同一個生態域會重覆查。
 * 查到的設定和 {@code environmentAttributes().getValue(NATURAL_MOB_SPAWNS, pos)} 相同。
 *
 * <p>只有這一輪清點期間有效。中間如果有人改生態域，下一輪會重新查。
 */
public final class SpawnBiomes {

    private static final ThreadLocal<Cache> CACHE = ThreadLocal.withInitial(Cache::new);

    private SpawnBiomes() {}

    /** 開始這一輪清點。之後同一條執行緒上的查詢可以重用結果。 */
    public static void begin(final ServerLevel level) {
        final Cache cache = CACHE.get();
        cache.level = level;
        cache.biomeCache = level.environmentAttributes().lightcone$positionalLayers(EnvironmentAttributes.NATURAL_MOB_SPAWNS) <= 1;
        cache.clearLookups();
    }

    /** 結束這一輪清點，丟掉快取。 */
    public static void end() {
        final Cache cache = CACHE.get();
        cache.level = null;
        cache.clearLookups();
    }

    /** 外掛可能改過生態域。下一格重新查，這一輪的快取仍留著。 */
    public static void forget() {
        CACHE.get().clearLookups();
    }

    /** 這個位置的自然生怪設定。沒有開始清點時，直接照原本的方式查。 */
    public static MobSpawnSettings naturalSpawns(final ServerLevel level, final BlockPos pos) {
        final Cache cache = CACHE.get();
        if (cache.level != level) {
            return level.environmentAttributes().getValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, pos);
        }
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        if (cache.hasPos && cache.x == x && cache.y == y && cache.z == z) {
            return cache.settings;
        }
        if (cache.biomeCache) {
            final Holder<Biome> biome = level.getBiomeManager().getBiome(x, y, z);
            if (cache.biome == biome && cache.settings != null) {
                cache.remember(x, y, z, biome, cache.settings);
                return cache.settings;
            }
            final MobSpawnSettings settings = level.environmentAttributes().getValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, pos);
            cache.remember(x, y, z, biome, settings);
            return settings;
        }
        final MobSpawnSettings settings = level.environmentAttributes().getValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, pos);
        cache.remember(x, y, z, null, settings);
        return settings;
    }

    private static final class Cache {
        private @Nullable ServerLevel level;
        private boolean biomeCache;
        private boolean hasPos;
        private int x;
        private int y;
        private int z;
        private @Nullable Holder<Biome> biome;
        private @Nullable MobSpawnSettings settings;

        private void remember(final int x, final int y, final int z, final @Nullable Holder<Biome> biome, final MobSpawnSettings settings) {
            this.hasPos = true;
            this.x = x;
            this.y = y;
            this.z = z;
            this.biome = biome;
            this.settings = settings;
        }

        private void clearLookups() {
            this.hasPos = false;
            this.biome = null;
            this.settings = null;
        }
    }
}
