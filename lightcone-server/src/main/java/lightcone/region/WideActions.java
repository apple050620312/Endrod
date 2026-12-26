package lightcone.region;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lightcone.config.LightConeConfig;
import lightcone.plugin.ActionHold;
import lightcone.schedule.NextTick;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 範圍可能比區域緩衝還大的單次動作，例如結構方塊。
 *
 * <p>範圍都屬於目前區域時當場執行，和原版相同。否則先載入整個範圍，載入的區塊相連，所以會合併成同一個區域，再由那個區域
 * 執行；結果相同，只是晚幾個 tick。
 */
public final class WideActions {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 範圍外多載入的格數，邊緣的方塊更新才不會碰到別的區域。 */
    private static final int MARGIN = 16;
    /** 載入完成後等待區域合併的上限。 */
    private static final int MAX_ATTEMPTS = 600;
    /** 等待期間範圍又變大時，重新載入的上限。 */
    private static final int MAX_LOADS = 5;

    private final ServerLevel world;
    private final BlockPos at;
    private final Supplier<@Nullable BoundingBox> area;
    private final Runnable action;
    private final @Nullable Consumer<Exception> failed;
    private int loads;

    private WideActions(
        final ServerLevel world, final BlockPos at, final Supplier<@Nullable BoundingBox> area, final Runnable action, final @Nullable Consumer<Exception> failed
    ) {
        this.world = world;
        this.at = at;
        this.area = area;
        this.action = action;
        this.failed = failed;
    }

    /**
     * @param at 動作的起點，延後時由擁有它的區域執行
     * @param area 動作的範圍，執行前會重新計算；{@code null} 代表只動到起點
     * @param action 延後時起點可能已經改變，要自己重新檢查
     * @param failed 延後的動作丟出例外時呼叫，原本的呼叫者已經攔不到；{@code null} 代表照常丟出。當場執行時一律照常丟出
     */
    public static void run(
        final ServerLevel world, final BlockPos at, final Supplier<@Nullable BoundingBox> area, final Runnable action, final @Nullable Consumer<Exception> failed
    ) {
        final Span span = Span.of(at, area.get());
        if (span.isReady(world)) {
            action.run();
            return;
        }
        new WideActions(world, at.immutable(), area, action, failed).load(span);
    }

    private void load(final Span span) {
        ++this.loads;
        this.world.moonrise$loadChunksAsync(
            span.minX, span.maxX, span.minZ, span.maxZ, Priority.HIGHER, chunks -> this.attempt(span, new Tickets(this.world, chunks), 1)
        );
    }

    private void attempt(final Span loaded, final Tickets tickets, final int count) {
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(this.world, this.at.getX() >> 4, this.at.getZ() >> 4, () -> {
            boolean again = false;
            Span wider = null;
            try {
                ActionHold.beforeUnit(ActionHold.ANY);
                final Span span = Span.of(this.at, this.area.get()); // 等待期間設定可能被改過
                if (span.isReady(this.world)) {
                    this.action.run();
                } else if (loaded.contains(span) && count < MAX_ATTEMPTS) {
                    again = true;
                } else if (!loaded.contains(span) && this.loads < MAX_LOADS) {
                    wider = span;
                } else if (loaded.contains(span)) {
                    LOGGER.error("{} {} 的動作範圍一直沒有合併成同一個區域，已放棄", this.world.dimension().identifier(), this.at);
                } else {
                    LOGGER.error("{} {} 的動作範圍在等待期間一直變大，載入 {} 次仍然不夠，已放棄", this.world.dimension().identifier(), this.at, this.loads);
                }
            } catch (final Exception ex) {
                if (this.failed == null) {
                    throw ex;
                }
                this.failed.accept(ex);
            } finally {
                if (!again) {
                    tickets.release();
                }
            }
            if (again) {
                NextTick.region(() -> this.attempt(loaded, tickets, count + 1));
            } else if (wider != null) {
                this.load(wider);
            }
        });
    }

    /** 動作連同外圍需要的區塊。 */
    record Span(int minX, int minZ, int maxX, int maxZ) {

        static Span of(final BlockPos at, final @Nullable BoundingBox area) {
            if (area == null) {
                return new Span(at.getX() >> 4, at.getZ() >> 4, at.getX() >> 4, at.getZ() >> 4);
            }
            return new Span(
                Math.min(area.minX(), at.getX()) - MARGIN >> 4, Math.min(area.minZ(), at.getZ()) - MARGIN >> 4,
                Math.max(area.maxX(), at.getX()) + MARGIN >> 4, Math.max(area.maxZ(), at.getZ()) + MARGIN >> 4
            );
        }

        boolean contains(final Span other) {
            return other.minX >= this.minX && other.minZ >= this.minZ && other.maxX <= this.maxX && other.maxZ <= this.maxZ;
        }

        boolean isReady(final ServerLevel world) {
            return !LightConeConfig.get().regions.waitForChunks() || TickThread.isShutdownThread()
                || TickThread.isTickThreadFor(world, this.minX, this.minZ, this.maxX, this.maxZ);
        }
    }

    /** 執行完之前留住載入的區塊。 */
    private static final class Tickets {

        private final ServerLevel world;
        private final Long id = ChunkTaskScheduler.getNextChunkLoadId();
        private final List<ChunkPos> chunks = new ArrayList<>();

        Tickets(final ServerLevel world, final List<ChunkAccess> loaded) {
            this.world = world;
            for (final ChunkAccess chunk : loaded) {
                this.chunks.add(chunk.getPos());
                this.holders().addTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk.getPos(), ChunkHolderManager.FULL_LOADED_TICKET_LEVEL, this.id);
            }
        }

        void release() {
            for (final ChunkPos chunk : this.chunks) {
                this.holders().removeTicketAtLevel(ChunkTaskScheduler.CHUNK_LOAD, chunk, ChunkHolderManager.FULL_LOADED_TICKET_LEVEL, this.id);
            }
        }

        private ChunkHolderManager holders() {
            return this.world.moonrise$getChunkTaskScheduler().chunkHolderManager;
        }
    }
}
