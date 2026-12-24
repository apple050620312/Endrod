package lightcone.handoff;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType;
import com.mojang.logging.LogUtils;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lightcone.event.CanvasEvents;
import lightcone.plugin.MobHold;
import lightcone.plugin.TrackingEvents;
import lightcone.world.WorldUnloadedException;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * 一組（載具與所有乘客）正在交接的實體。
 *
 * <p>順序固定是：從來源區域完整移除、逐段前進、在終點放進目的地。途中實體不屬於任何區域，
 * 只有正在處理它的區域可以存取，見 {@link #isHandledBy}。
 */
public final class Transit {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 沿途載入的區塊只留一小段時間，後面的實體經過時會延長。 */
    private static final TicketType PATH_TICKET = ChunkSystemTicketType.create("lightcone:handoff_path", Long::compareTo, 60L);
    /** 留住出發的區塊，停止伺服器時才有地方存檔。 */
    private static final TicketType ORIGIN_TICKET = ChunkSystemTicketType.create("lightcone:handoff_origin", Long::compareTo);
    private static final AtomicLong IDS = new AtomicLong();

    final ServerLevel world;
    final Motion motion;
    /** 載具在前，乘客在後。只有取得處理權的執行緒可以換掉。 */
    volatile Entity[] entities;
    final long origin;

    private final Long id = IDS.incrementAndGet();
    /** 和 {@link #entities} 的順序相同。 */
    private Vec3[] originPositions;
    private final long originTick;
    private final long originRedstoneTime;
    // 其他不是 final 的欄位與 motion 都只有取得處理權的執行緒可以存取
    private final Turns turns = new Turns();
    private volatile ThreadedRegionizer.ThreadedRegion<?, ?> handler;
    private boolean finished;
    private boolean homeFailed;
    /** 不再前進，要放回出發位置。 */
    private boolean returning;
    private long loadTick = -1;
    private int loadsThisTick;

    private Transit(final ServerLevel world, final Entity root, final Motion motion) {
        this.world = world;
        this.motion = motion;
        final List<Entity> all = new ArrayList<>();
        all.add(root);
        root.getIndirectPassengers().forEach(all::add);
        this.entities = all.toArray(new Entity[0]);
        this.originPositions = all.stream().map(Entity::position).toArray(Vec3[]::new);
        this.origin = CoordinateUtils.getChunkKey(root.chunkPosition());
        this.originTick = RegionizedServer.getCurrentTick();
        this.originRedstoneTime = TickRegionScheduler.getCurrentRegionizedWorldData().getRedstoneGameTime();
    }

    /** 這個區域是否正在處理交接中的實體。 */
    public boolean isHandledBy(final ThreadedRegionizer.ThreadedRegion<?, ?> region) {
        return region != null && this.handler == region;
    }

    /**
     * 實體的 tick 結束後呼叫，讓它帶著剩下的移動離開。
     *
     * @return false 表示沒有離開，呼叫端照常繼續
     */
    public static boolean depart(final Entity root) {
        final Motion motion = root.pendingMotion;
        root.pendingMotion = null;
        final Vec3 start = root.position();
        if (motion == null || root.isRemoved() || root.isPassenger() || !motion.beforeDeparture(root)) {
            return false;
        }
        if (root instanceof final Mob mob && MobHold.lostBeforeGoals(mob, false)) {
            return false; // 離開之前會停下牠正在做的事，外掛的行為要先排隊
        }
        for (final Entity passenger : root.getIndirectPassengers()) {
            if (passenger instanceof final Mob mob && MobHold.lostBeforeGoals(mob, false)) {
                return false;
            }
        }
        if (root.isPassenger() || !root.position().equals(start)) {
            return false; // 出發前觸發的事件把它傳走或讓它坐上載具，這次移動作廢
        }
        if (motion instanceof final BoxMotion box && box.passesWalls() && CanvasEvents.leaveRegion(root, box.requested())) {
            return root.isRemoved() || !TickThread.isTickThreadFor(root);
        }
        final ServerLevel world = (ServerLevel)root.level();
        final Transit transit = new Transit(world, root, motion);
        for (final Entity entity : transit.entities) {
            if (!world.getCurrentWorldData().hasEntity(entity)) {
                return false; // 有乘客還沒加入世界，整組留在原地
            }
        }
        final ChunkHolderManager chunks = world.moonrise$getChunkTaskScheduler().chunkHolderManager;
        chunks.addTicketAtLevel(ORIGIN_TICKET, transit.origin, ChunkHolderManager.FULL_LOADED_TICKET_LEVEL, transit.id);
        try {
            for (final Entity entity : transit.entities) {
                entity.prepareHandoff();
                entity.handoff = transit;
                world.moonrise$getEntityLookup().detachForHandoff(entity);
            }
        } catch (final Throwable thr) {
            LOGGER.error("實體無法離開區域，留在原地：{}", root, thr);
            transit.abandon();
        }
        world.transits.add(transit);
        TrackingEvents.finish(); // 目的地可能馬上又讓同一位玩家看到，停止看到的事件要先通知
        transit.proceed();
        return true;
    }

    /** 安排下一步並交出處理權。只有正在處理的執行緒可以呼叫。 */
    private void proceed() {
        final int chunkX;
        final int chunkZ;
        final boolean load;
        try {
            if (this.returning) {
                chunkX = CoordinateUtils.getChunkX(this.origin);
                chunkZ = CoordinateUtils.getChunkZ(this.origin);
            } else if (this.finished) {
                final Vec3 to = this.motion.destination();
                chunkX = CoordinateUtils.getChunkX(to);
                chunkZ = CoordinateUtils.getChunkZ(to);
            } else {
                chunkX = this.motion.chunkX();
                chunkZ = this.motion.chunkZ();
            }

            load = Motion.loaded(this.world, chunkX, chunkZ) == null;
            if (load) {
                if (!this.returning && !this.takeLoad()) {
                    this.world.transits.waitForLoads(this, this.turns.release());
                    return;
                }
                this.loadAhead(chunkX, chunkZ);
                this.addPathTicket(chunkX, chunkZ);
            }
        } catch (final Throwable thr) {
            LOGGER.error("無法安排交接中的實體，稍後放回出發位置：{}", this.entities[0], thr);
            this.returning = true;
            this.turns.release();
            return;
        }

        final int stage = this.turns.release();
        try {
            if (load) {
                // callback 可能在別的實體 tick 到一半時執行，必須再排一次
                this.world.moonrise$getChunkTaskScheduler().scheduleChunkLoad(chunkX, chunkZ, ChunkStatus.FULL, true, Priority.HIGHER,
                    chunk -> this.runAt(chunkX, chunkZ, stage));
            } else {
                this.runAt(chunkX, chunkZ, stage);
            }
        } catch (final Throwable thr) {
            // 不能丟回呼叫端：實體的 tick 出錯時會被移除
            LOGGER.error("無法安排交接中的實體，稍後再試", thr);
        }
    }

    /** 等到載入額度之後繼續。 */
    void proceedAfterWaiting(final int stage) {
        if (this.turns.begin(stage)) {
            this.proceed();
        }
    }

    /** 太久沒有進展，而且沒有人正在處理時，重新安排一次。 */
    void retryIfStalled(final long now, final long limit) {
        if (this.turns.beginIfStalled(now, limit)) {
            this.proceed();
        }
    }

    /** 停止伺服器時取得處理權，之後排定的步驟都會作廢。 */
    boolean takeForShutdown() {
        return this.turns.take();
    }

    private void loadAhead(final int chunkX, final int chunkZ) {
        if (this.finished || this.returning) {
            return;
        }
        final long[] ahead = new long[HandoffConfig.CHUNK_LOADS_PER_ENTITY];
        final int count = this.motion.upcoming(ahead);
        for (int i = 0; i < count; ++i) {
            final int x = CoordinateUtils.getChunkX(ahead[i]);
            final int z = CoordinateUtils.getChunkZ(ahead[i]);
            if ((x == chunkX && z == chunkZ) || Motion.loaded(this.world, x, z) != null) {
                continue;
            }
            if (!this.takeLoad()) {
                return;
            }
            this.addPathTicket(x, z);
            this.world.moonrise$getChunkTaskScheduler().scheduleChunkLoad(x, z, ChunkStatus.FULL, true, Priority.NORMAL, null);
        }
    }

    private void addPathTicket(final int chunkX, final int chunkZ) {
        this.world.moonrise$getChunkTaskScheduler().chunkHolderManager
            .addTicketAtLevel(PATH_TICKET, CoordinateUtils.getChunkKey(chunkX, chunkZ), ChunkHolderManager.FULL_LOADED_TICKET_LEVEL, Long.valueOf(0L));
    }

    private boolean takeLoad() {
        final long tick = this.world.transits.tick();
        if (tick != this.loadTick) {
            this.loadTick = tick;
            this.loadsThisTick = 0;
        }
        if (this.loadsThisTick >= HandoffConfig.CHUNK_LOADS_PER_ENTITY || !this.world.transits.takeLoad()) {
            return false;
        }
        ++this.loadsThisTick;
        return true;
    }

    private void runAt(final int chunkX, final int chunkZ, final int stage) {
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(this.world, chunkX, chunkZ, () -> this.run(stage));
    }

    private void run(final int stage) {
        if (!this.turns.begin(stage)) {
            return; // 已經重新安排過，或停止伺服器時已經放回去
        }
        this.handler = TickRegionScheduler.getCurrentRegion();
        boolean landed = false;
        try {
            if (this.dropRemoved()) {
                return;
            }
            if (this.returning) {
                landed = this.canLand(this.originPositions[0]) && this.place(this.originPositions[0]);
            } else {
                if (!this.finished && this.motion.advance(this.world)) {
                    this.finished = true;
                }
                // 前進時觸發的事件也可能移除實體
                if (this.dropRemoved()) {
                    return;
                }
                landed = !this.returning && this.finished && this.canLand(this.motion.destination()) && this.place(this.motion.destination());
            }
        } catch (final Throwable thr) {
            WorldUnloadedException.rethrow(thr);
            LOGGER.error("交接中的實體無法繼續前進，放回出發位置：{}", this.entities[0], thr);
            this.returning = true;
        }
        if (landed) {
            // 處理權不交出去，這一組到此結束
            if (!this.returning) {
                this.world.guardEntityTick(entity -> {
                    this.motion.finish(entity);
                    this.world.finishHandoffTick(entity);
                }, this.entities[0]);
            }
            return;
        }
        this.handler = null;
        if (this.homeFailed) {
            // 連出發位置都放不回去：留在交接中，過一段時間再試，停止伺服器時會直接存檔
            this.homeFailed = false;
            this.turns.release();
            return;
        }
        this.proceed();
    }

    /**
     * 途中被移除的實體不可以再放回世界。載具被移除時，乘客留在出發的位置。
     *
     * @return 全部都被移除，這一組到此結束
     */
    private boolean dropRemoved() {
        int left = 0;
        for (final Entity entity : this.entities) {
            if (!entity.isRemoved()) {
                ++left;
            }
        }
        if (left == this.entities.length) {
            return false;
        }
        if (this.entities[0].isRemoved()) {
            this.returning = true;
        }
        final Entity[] entities = new Entity[left];
        final Vec3[] positions = new Vec3[left];
        int next = 0;
        for (int i = 0; i < this.entities.length; ++i) {
            final Entity entity = this.entities[i];
            if (entity.isRemoved()) {
                entity.handoff = null;
            } else {
                entities[next] = entity;
                positions[next++] = this.originPositions[i];
            }
        }
        if (left == 0) {
            this.close();
            return true;
        }
        this.entities = entities;
        this.originPositions = positions;
        return false;
    }

    /** 不再有需要放回世界的實體。 */
    private void close() {
        this.world.transits.remove(this);
        this.world.moonrise$getChunkTaskScheduler().chunkHolderManager
            .removeTicketAtLevel(ORIGIN_TICKET, this.origin, ChunkHolderManager.FULL_LOADED_TICKET_LEVEL, this.id);
    }

    private boolean canLand(final Vec3 to) {
        final int chunkX = CoordinateUtils.getChunkX(to);
        final int chunkZ = CoordinateUtils.getChunkZ(to);
        return Motion.owns(this.world, chunkX, chunkZ) && Motion.loaded(this.world, chunkX, chunkZ) != null;
    }

    /**
     * 全部放進目前的區域。任何一個失敗就全部拿出來，改成放回出發位置。
     *
     * <p>全部放好之前，這一組仍然留在 {@link WorldTransits} 裡，不會有哪個實體兩邊都沒有。
     */
    private boolean place(final Vec3 to) {
        final Entity root = this.entities[0];
        final Vec3 offset = to.subtract(root.position());
        try {
            for (final Entity entity : this.entities) {
                Vec3 position = entity == root ? to : entity.position().add(offset);
                if (!this.canLand(position)) {
                    position = to; // 乘客離載具太遠，下一個 tick 會照載具的位置調整
                }
                entity.setPosRaw(position.x, position.y, position.z, true);
                this.world.moonrise$getEntityLookup().attachFromHandoff(entity);
            }
        } catch (final Throwable thr) {
            LOGGER.error("無法把交接中的實體放進{}：{}", this.returning ? "出發位置，稍後再試" : "終點，放回出發位置", root, thr);
            this.homeFailed = this.returning;
            this.abandon();
            return false;
        }

        for (final Entity entity : this.entities) {
            entity.handoff = null;
        }
        // 已經在世界裡了，後面出錯也不可以再放一次
        try {
            this.close();
            final long tickOffset = RegionizedServer.getCurrentTick() - this.originTick;
            final long redstoneOffset = TickRegionScheduler.getCurrentRegionizedWorldData().getRedstoneGameTime() - this.originRedstoneTime;
            for (final Entity entity : this.entities) {
                entity.updateTicks(tickOffset, redstoneOffset);
            }
        } catch (final Throwable thr) {
            LOGGER.error("交接完成後無法更新實體：{}", root, thr);
        }
        return true;
    }

    /** 進出區域做到一半失敗時，讓每個實體都回到「不在任何區域」的狀態，並改成放回出發位置。 */
    private void abandon() {
        this.returning = true;
        for (final Entity entity : this.entities) {
            entity.handoff = this;
            this.world.moonrise$getEntityLookup().abandonForHandoff(entity);
        }
        // 停止伺服器時會照實體目前的位置存檔，必須在出發的區塊裡
        for (int i = 0; i < this.entities.length; ++i) {
            final Vec3 position = this.originPositions[i];
            this.entities[i].setPosRaw(position.x, position.y, position.z, true);
        }
    }
}
