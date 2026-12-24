package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.common.time.TickData;
import ca.spottedleaf.concurrentutil.lock.ReentrantAreaLock;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.JigsawBlockEntity;
import org.junit.jupiter.api.Test;

/** 外掛編譯時記下的伺服器成員都要找得到，名稱與型別要完全相同。{@link MethodHandles.Lookup} 的找法和外掛的位元組碼相同。 */
class PluginLinksTest {

    private static final MethodHandles.Lookup PLUGIN = MethodHandles.publicLookup();

    /** squaremap 讀取區塊快照時使用。 */
    @Test
    void areaLocks() {
        assertDoesNotThrow(() -> PLUGIN.findGetter(ChunkTaskScheduler.class, "schedulingLockArea", ReentrantAreaLock.class));
        assertDoesNotThrow(() -> PLUGIN.findGetter(ChunkHolderManager.class, "ticketLockArea", ReentrantAreaLock.class));
    }

    /** 包裝過的和外掛拿到的是同一把。 */
    @Test
    void theOriginalLockIsTheSameLock() {
        final AreaLock lock = new AreaLock(4);
        final ReentrantAreaLock.Node node = lock.original().lock(3, 5);
        assertTrue(lock.isHeldByCurrentThread(3, 5));
        lock.original().unlock(node);
        assertTrue(!lock.isHeldByCurrentThread(3, 5));
    }

    /** Skyllia 與 FoliaPAPIExpansion 顯示區域的 TPS 時使用。 */
    @Test
    void tickReports() {
        for (final String window : new String[] {"5s", "15s", "1m", "5m", "15m"}) {
            assertDoesNotThrow(() -> PLUGIN.findVirtual(TickRegionScheduler.RegionScheduleHandle.class, "getTickReport" + window,
                MethodType.methodType(TickData.TickReportData.class, long.class)));
        }
    }

    @Test
    void paperSignatures() {
        assertDoesNotThrow(() -> PLUGIN.findConstructor(BlockEntityType.class, MethodType.methodType(void.class, BlockEntityType.BlockEntitySupplier.class, Set.class)));
        assertDoesNotThrow(() -> PLUGIN.findVirtual(JigsawBlockEntity.class, "generate", MethodType.methodType(void.class, ServerLevel.class, int.class, boolean.class)));
    }
}
