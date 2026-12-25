package lightcone.world;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSpawnOverride;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.apache.commons.lang3.mutable.MutableBoolean;
import org.jspecify.annotations.Nullable;

/**
 * 一個區域這一輪自然生怪共用的查詢。
 *
 * <p>每次嘗試都會重查生態域、生怪設定、方塊與建築參照。同一格、同一個已載入區塊查到的結果和原本逐次查相同。
 * 外掛跑過之後丟掉這些結果，下一格重新查。
 */
public final class SpawnPass {

    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    private SpawnPass() {}

    /** 開始這一輪清點與生怪。 */
    public static void begin(final ServerLevel level) {
        final State state = STATE.get();
        state.level = level;
        state.clearLookups();
        SpawnBiomes.begin(level);
    }

    /** 結束這一輪，丟掉快取。沒有開始時也可以呼叫。 */
    public static void end() {
        final State state = STATE.get();
        state.level = null;
        state.clearLookups();
        SpawnBiomes.end();
    }

    /** 外掛可能改過世界。已載入區塊的建築參照下一格再取，生態域與方塊也重新查。 */
    public static void pluginRan() {
        STATE.get().clearLookups();
        SpawnBiomes.forget();
    }

    /** 這個位置的自然生怪設定，和直接查 {@code NATURAL_MOB_SPAWNS} 相同。 */
    public static MobSpawnSettings naturalSpawns(final ServerLevel level, final BlockPos pos) {
        return SpawnBiomes.naturalSpawns(level, pos);
    }

    /** 這個位置的生態域，和 {@code level.getBiome(pos)} 相同。 */
    public static Holder<Biome> biome(final ServerLevel level, final BlockPos pos) {
        final State state = STATE.get();
        if (state.level != level) {
            return level.getBiome(pos);
        }
        final int x = pos.getX();
        final int y = pos.getY();
        final int z = pos.getZ();
        if (state.hasBiome && state.biomeX == x && state.biomeY == y && state.biomeZ == z && state.biome != null) {
            return state.biome;
        }
        final Holder<Biome> biome = level.getBiome(pos);
        state.hasBiome = true;
        state.biomeX = x;
        state.biomeY = y;
        state.biomeZ = z;
        state.biome = biome;
        return biome;
    }

    /**
     * 生怪起點的方塊，和 {@code getBlockStateIfLoadedAndInBounds} 相同。
     * 起點在這個已載入區塊裡，而且沒有人在暫存樹木方塊時，直接讀這個區塊。
     */
    public static @Nullable BlockState startState(final ServerLevel level, final ChunkAccess chunk, final BlockPos pos) {
        if (!level.getWorldBorder().isWithinBounds(pos)) {
            return null;
        }
        if (capturing(level) || STATE.get().level != level || !contains(chunk, pos)) {
            return level.getBlockStateIfLoaded(pos);
        }
        if (level.isOutsideBuildHeight(pos)) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        return chunk.getBlockState(pos);
    }

    /** 和 {@code isLoadedAndInBounds} 相同。位置在這個已載入區塊裡時，只再檢查世界邊界。 */
    public static boolean loadedAndInBounds(final ServerLevel level, final ChunkAccess chunk, final BlockPos pos) {
        if (!level.getWorldBorder().isWithinBounds(pos)) {
            return false;
        }
        if (STATE.get().level == level && contains(chunk, pos)) {
            return true;
        }
        return level.getChunkIfLoadedImmediately(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    /** 和原本的區塊判斷相同：位置在目前區塊裡，或那個區塊可以生怪。 */
    public static boolean sameChunkOrSpawnable(final ServerLevel level, final ChunkAccess chunk, final BlockPos pos) {
        final ChunkPos chunkPos = ChunkPos.containing(pos);
        return chunkPos.equals(chunk.getPos()) || level.canSpawnEntitiesInChunk(chunkPos);
    }

    /**
     * 這個位置的生怪清單。地獄要塞的判斷仍走原本的方法。
     * 已載入區塊的建築參照和 {@code getAllStructuresAt} 相同；沒有覆寫時，清單就是該生態域的生怪設定。
     */
    public static WeightedList<MobSpawnSettings.SpawnerData> mobsAt(
        final ServerLevel level,
        final StructureManager structureManager,
        final ChunkGenerator generator,
        final MobCategory category,
        final BlockPos pos
    ) {
        if (NaturalSpawner.isInNetherFortressBounds(pos, level, category, structureManager)) {
            return net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure.FORTRESS_ENEMIES;
        }
        final Map<Structure, LongSet> references = references(level, pos);
        if (references == null) {
            return generator.getMobsAt(level, structureManager, category, pos);
        }
        for (final Map.Entry<Structure, LongSet> entry : references.entrySet()) {
            final Structure structure = entry.getKey();
            final StructureSpawnOverride override = structure.spawnOverrides().get(category);
            if (override == null) {
                continue;
            }
            final MutableBoolean inside = new MutableBoolean(false);
            final java.util.function.Predicate<StructureStart> check = override.boundingBox() == StructureSpawnOverride.BoundingBoxType.PIECE
                ? start -> structureManager.structureHasPieceAt(pos, start)
                : start -> start.getBoundingBox().isInside(pos);
            structureManager.fillStartsForStructure(structure, entry.getValue(), start -> {
                if (inside.isFalse() && check.test(start)) {
                    inside.setTrue();
                }
            });
            if (inside.isTrue()) {
                return override.spawns();
            }
        }
        return naturalSpawns(level, pos).getMobsToSpawn(category);
    }

    private static @Nullable Map<Structure, LongSet> references(final ServerLevel level, final BlockPos pos) {
        final State state = STATE.get();
        if (state.level != level) {
            return null;
        }
        final int chunkX = SectionPos.blockToSectionCoord(pos.getX());
        final int chunkZ = SectionPos.blockToSectionCoord(pos.getZ());
        final long key = ChunkPos.pack(chunkX, chunkZ);
        if (state.hasReferences && state.referenceKey == key && state.references != null) {
            return state.references;
        }
        final LevelChunk chunk = level.getChunkSource().getChunkAtIfLoadedImmediately(chunkX, chunkZ);
        if (chunk == null) {
            return null;
        }
        final Map<Structure, LongSet> references = chunk.getAllReferences();
        state.hasReferences = true;
        state.referenceKey = key;
        state.references = references;
        return references;
    }

    private static boolean contains(final ChunkAccess chunk, final BlockPos pos) {
        return chunk.getPos().x() == pos.getX() >> 4 && chunk.getPos().z() == pos.getZ() >> 4;
    }

    private static boolean capturing(final ServerLevel level) {
        final io.papermc.paper.threadedregions.RegionizedWorldData data =
            io.papermc.paper.threadedregions.TickRegionScheduler.getCurrentRegionizedWorldData();
        return data != null && data.world == level && data.captureTreeGeneration;
    }

    private static final class State {
        private @Nullable ServerLevel level;
        private boolean hasBiome;
        private int biomeX;
        private int biomeY;
        private int biomeZ;
        private @Nullable Holder<Biome> biome;
        private boolean hasReferences;
        private long referenceKey;
        private @Nullable Map<Structure, LongSet> references;

        private void clearLookups() {
            this.hasBiome = false;
            this.biome = null;
            this.hasReferences = false;
            this.references = null;
        }
    }
}
