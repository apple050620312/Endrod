package lightcone.world;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jspecify.annotations.Nullable;

/**
 * 建築從哪個區塊開始。區塊只記得經過它的建築的起點，最遠在 8 個區塊外；從存檔讀回來的區塊，起點不一定有載入，
 * 縮小區域之後也不一定屬於目前的區域。
 *
 * <p>只讀到「建築起點」這個階段不需要任何區域的執行緒，可以直接等待，不會互相卡住。自然生怪每個 tick 都會問同一個起點，
 * 所以讀過的結果保留一小段時間；建築產生之後不會再改變。
 */
public final class StructureStarts {

    private static final long KEEP_NANOS = TimeUnit.MINUTES.toNanos(1L);
    private static final int MAX_CHUNKS = 512;

    private record Stored(Map<Structure, StructureStart> starts, long since) {}

    private final ServerLevel world;
    /** 只放不屬於讀取者的區域、又沒有載入的區塊。 */
    private final ConcurrentHashMap<Long, Stored> stored = new ConcurrentHashMap<>();

    public StructureStarts(final ServerLevel world) {
        this.world = world;
    }

    public @Nullable StructureStart get(final Structure structure, final int chunkX, final int chunkZ) {
        final ChunkAccess loaded = this.world.moonrise$getSpecificChunkIfLoaded(chunkX, chunkZ, ChunkStatus.STRUCTURE_STARTS);
        if (loaded != null) {
            return loaded.getStartForStructure(structure);
        }
        if (!TickThread.isTickThread() || TickThread.isTickThreadFor(this.world, chunkX, chunkZ)) {
            return this.world.getChunk(chunkX, chunkZ, ChunkStatus.STRUCTURE_STARTS).getStartForStructure(structure);
        }
        final long now = System.nanoTime();
        final Long key = CoordinateUtils.getChunkKey(chunkX, chunkZ);
        Stored found = this.stored.get(key);
        if (found == null || now - found.since > KEEP_NANOS) {
            found = new Stored(Map.copyOf(this.world.moonrise$syncLoadNonFull(chunkX, chunkZ, ChunkStatus.STRUCTURE_STARTS).getAllStarts()), now);
            if (this.stored.size() >= MAX_CHUNKS) {
                this.stored.values().removeIf(old -> now - old.since > KEEP_NANOS);
                if (this.stored.size() >= MAX_CHUNKS) {
                    this.stored.clear();
                }
            }
            this.stored.put(key, found);
        }
        return found.starts.get(structure);
    }
}
