package lightcone.region;

import ca.spottedleaf.concurrentutil.lock.ReentrantAreaLock;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.patches.chunk_system.player.RegionizedPlayerChunkLoader;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightInterface;
import java.util.function.BooleanSupplier;
import lightcone.plugin.AreaLock;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;

/**
 * 工作參照：讓某個位置一直屬於區域，但不載入區塊。
 *
 * <p>同一個 section 的登記與取消必須互斥，由票券鎖保證。持有排程鎖或分組器的鎖時不可以呼叫。
 */
public final class RegionReferences {

    private RegionReferences() {}

    public static void add(final ServerLevel world, final long chunkKey) {
        addOnce(world, chunkKey, () -> true, () -> {});
    }

    /**
     * 持有票券鎖時檢查 {@code needed}，是 true 才新增，加完再執行 {@code added}。用來避免多條執行緒重複新增同一個參照。
     *
     * <p>順序不可以對調：其他執行緒不持鎖就會讀取 {@code added} 設定的旗標，看到之後會假設區域已經存在。
     */
    public static void addOnce(final ServerLevel world, final long chunkKey, final BooleanSupplier needed, final Runnable added) {
        final int chunkX = CoordinateUtils.getChunkX(chunkKey);
        final int chunkZ = CoordinateUtils.getChunkZ(chunkKey);
        final AreaLock lock = world.moonrise$getChunkTaskScheduler().chunkHolderManager.ticketLockArea;
        final ReentrantAreaLock.Node node = lock.lock(chunkX, chunkZ);
        try {
            if (needed.getAsBoolean()) {
                world.regioniser.addReference(chunkX, chunkZ);
                added.run();
            }
        } finally {
            lock.unlock(node);
        }
    }

    public static void remove(final ServerLevel world, final long chunkKey) {
        final int chunkX = CoordinateUtils.getChunkX(chunkKey);
        final int chunkZ = CoordinateUtils.getChunkZ(chunkKey);
        final AreaLock lock = world.moonrise$getChunkTaskScheduler().chunkHolderManager.ticketLockArea;
        final ReentrantAreaLock.Node node = lock.lock(chunkX, chunkZ);
        try {
            world.regioniser.removeReference(chunkX, chunkZ);
        } finally {
            lock.unlock(node);
        }
    }

    /**
     * 這張票券是否要同時留住區域。低於完整載入等級的票券不會讓區塊計入切區，所以要另外持有參照。
     *
     * <p>預設都要留住，只排除確定不需要的。新增票券時忘了處理，頂多讓區域大一點，不會讓區域在途中消失。
     */
    public static boolean isHeldByTicket(final TicketType type, final int level) {
        return level > ChunkHolderManager.FULL_LOADED_TICKET_LEVEL && CompactRegions.enabled()
            // 視野外圈的預先載入，沒有回呼。玩家周圍由 PlayerRegionHold 留住
            && type != RegionizedPlayerChunkLoader.PLAYER_TICKET
            && type != RegionizedPlayerChunkLoader.PLAYER_TICKET_DELAYED
            // 只用來延後下一次卸載檢查
            && type != ChunkHolderManager.UNLOAD_COOLDOWN
            // 呼叫的執行緒會原地等到載入完成，沒有回呼
            && type != ChunkTaskScheduler.NON_FULL_CHUNK_LOAD
            // 光照在工作執行緒上計算，只需要區塊不被卸載
            && type != StarLightInterface.CHUNK_WORK_TICKET;
    }
}
