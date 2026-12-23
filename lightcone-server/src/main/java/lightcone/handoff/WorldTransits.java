package lightcone.handoff;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import org.slf4j.Logger;

/** 一個世界裡正在交接的實體，以及它們載入區塊的額度。 */
public final class WorldTransits {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 多久沒有進展就重新安排一次。 */
    private static final long STALL_NANOS = 10_000_000_000L;

    /** {@code stage} 是開始等待時的步驟，等待期間重新安排過就作廢。 */
    private record Waiting(Transit transit, int stage) {}

    private final Set<Transit> active = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<Waiting> waiting = new ConcurrentLinkedQueue<>();
    private final AtomicInteger loadsLeft = new AtomicInteger(HandoffConfig.CHUNK_LOADS_PER_WORLD);
    private volatile long tick;

    public final LongAdder departed = new LongAdder();
    public final LongAdder arrived = new LongAdder();
    public final LongAdder chunkLoads = new LongAdder();

    void add(final Transit transit) {
        this.active.add(transit);
        this.departed.increment();
    }

    /** 已經放回世界。 */
    void remove(final Transit transit) {
        if (this.active.remove(transit)) {
            this.arrived.increment();
        }
    }

    public int size() {
        return this.active.size();
    }

    long tick() {
        return this.tick;
    }

    boolean takeLoad() {
        if (this.loadsLeft.getAndDecrement() > 0) {
            this.chunkLoads.increment();
            return true;
        }
        this.loadsLeft.incrementAndGet();
        return false;
    }

    void waitForLoads(final Transit transit, final int stage) {
        this.waiting.add(new Waiting(transit, stage));
    }

    /** 由全域執行緒每個 tick 呼叫一次。 */
    public void tickGlobal() {
        ++this.tick;
        this.loadsLeft.set(HandoffConfig.CHUNK_LOADS_PER_WORLD);
        for (int i = this.waiting.size(); i > 0; --i) {
            final Waiting next = this.waiting.poll();
            if (next == null) {
                break;
            }
            next.transit.proceedAfterWaiting(next.stage);
        }
        if (this.tick % 100 == 0 && !this.active.isEmpty()) {
            final long now = System.nanoTime();
            for (final Transit transit : this.active) {
                transit.retryIfStalled(now, STALL_NANOS);
            }
        }
    }

    /**
     * 停止伺服器或卸載世界時，把還在交接的實體放回出發的位置，讓它跟著那裡的區塊存檔。
     *
     * <p>必須在所有區域都停止之後、存檔之前呼叫；目前的關閉執行緒必須能代表該區域。
     */
    public void finishForShutdown(final ServerLevel world) {
        int saved = 0;
        for (final Transit transit : this.active) {
            if (!TickThread.isTickThreadFor(world, CoordinateUtils.getChunkX(transit.origin), CoordinateUtils.getChunkZ(transit.origin))
                || !transit.takeForShutdown() && !world.lightcone$state.isClosed()) { // 世界卸載時，正在處理的執行緒醒來後不會繼續
                continue;
            }
            for (final Entity entity : transit.entities) {
                try {
                    // 改成還沒加入世界的狀態，存檔時由所在區塊的區域存取
                    entity.setLevelCallback(EntityInLevelCallback.NULL);
                    entity.handoff = null;
                    if (entity.isRemoved()) {
                        continue;
                    }
                    if (!world.moonrise$getEntityLookup().addEntityForShutdownTeleportComplete(entity)) {
                        LOGGER.error("停止伺服器時無法放回交接中的實體 {}", entity);
                    }
                } catch (final Throwable thr) {
                    LOGGER.error("停止伺服器時無法放回交接中的實體 {}", entity, thr);
                }
            }
            this.active.remove(transit);
            ++saved;
        }
        if (saved != 0) {
            LOGGER.info("已把 {} 組交接中的實體放回出發位置", saved);
        }
    }

    /** 所有區域都處理過之後呼叫，正常情況不會有剩下的。 */
    public void checkEmptyForShutdown() {
        for (final Transit transit : this.active) {
            LOGGER.error("交接中的實體沒有存檔：{}", transit.entities[0]);
        }
    }
}
