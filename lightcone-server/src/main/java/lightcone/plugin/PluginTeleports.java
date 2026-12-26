package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import lightcone.config.LightConeConfig;
import lightcone.event.CanvasEvents;
import lightcone.event.TravelEvents;
import lightcone.region.ForeignMoves;
import lightcone.region.RiderRegions;
import lightcone.world.WorldUnloadedException;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/** 排隊的外掛使用的同步傳送：呼叫結束時對象已經在目的地。事件與載入區塊的行為和單一主執行緒的伺服器相同。 */
public final class PluginTeleports {

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private PluginTeleports() {}

    /** 對外掛來說已經完成的傳送。位置以這裡為準，實體真正移動要等目前的區塊操作做完。 */
    public record Deferred(ServerLevel world, Vec3 pos, float yaw, float pitch, PlayerTeleportEvent.TeleportCause cause, long flags, Location from) {
        public Location location() {
            return new Location(this.world.getWorld(), this.pos.x, this.pos.y, this.pos.z, this.yaw, this.pitch);
        }
    }

    /** 外掛讀取位置之前呼叫。 */
    public static Deferred deferred(final Entity entity) {
        final Deferred deferred = entity.lightcone$deferred;
        return deferred != null && PluginContext.inPluginCode() ? deferred : null;
    }

    /** 正在更新實體登記，不能載入目的地。下一個 tick 只執行最後一次。 */
    private static boolean defer(
        final Entity entity, final ServerLevel world, final Vec3 pos, final Float yaw, final Float pitch, final Vec3 velocity,
        final PlayerTeleportEvent.TeleportCause cause, final long flags
    ) {
        if (!ServerLevel.isInSpawnableBounds(BlockPos.containing(pos))) {
            return false;
        }
        final String plugin = PluginContext.current().plugin;
        if (!entity.getBukkitEntity().taskScheduler.schedule((final Entity current) -> finish(current, plugin), null, 1L)) {
            return false;
        }
        if (velocity != null) {
            entity.setDeltaMovement(velocity); // 外掛之後設定的速度要能蓋過它
        }
        entity.lightcone$deferred = new Deferred(world, pos, yaw == null ? entity.getYRot() : yaw, pitch == null ? entity.getXRot() : pitch, cause,
            flags & ~Entity.TELEPORT_FLAG_SYNC | Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_NO_EVENT, null);
        return true;
    }

    /** 和外掛當下直接傳送一樣，同步放到目的地並留著同一個物件。 */
    private static void finish(final Entity entity, final String plugin) {
        final PluginCalls.Scope scope = plugin == null ? null : PluginCalls.begin(plugin, false);
        try {
            final Deferred last = entity.lightcone$deferred; // 等權杖的期間，別的外掛可能又傳送了一次
            // 不論接下來有沒有傳送成功，外掛都要讀到真正的位置
            entity.lightcone$deferred = null;
            if (last == null) {
                return;
            }
            if (scope == null) {
                entity.teleportAsync(last.world, last.pos, last.yaw, last.pitch, null, last.cause, last.flags,
                    last.from == null ? null : arrived -> CanvasEvents.arrived(arrived, last.from, last.location(), last.cause));
            } else {
                final org.bukkit.craftbukkit.entity.CraftEntity bukkit = entity.getBukkitEntity();
                if (move(entity, last.world, last.pos, last.yaw, last.pitch, null, last.cause, last.flags & ~Entity.TELEPORT_FLAG_LOAD_CHUNK)) {
                    arrived(bukkit, last.from, last.location(), last.cause);
                }
            }
        } catch (final WorldUnloadedException thrown) {
            throw thrown;
        } catch (final RuntimeException thrown) {
            LOGGER.error("外掛 {} 的傳送沒有完成，對象留在原本的位置：{}", plugin, entity, thrown); // 丟出去會讓整個區域停止
        } finally {
            PluginCalls.exit(scope);
        }
    }

    /** 傳送又延後時，等真正抵達才觸發。 */
    private static void arrived(
        final org.bukkit.craftbukkit.entity.CraftEntity bukkit, final Location from, final Location to, final PlayerTeleportEvent.TeleportCause cause
    ) {
        if (from == null) {
            return;
        }
        final Entity entity = bukkit.getHandleRaw();
        final Deferred last = entity.lightcone$deferred;
        if (last == null) {
            if (entity instanceof ServerPlayer) {
                RegionAccess.follow(entity); // 換世界之後，目前區域仍是呼叫者的
            }
            CanvasEvents.arrived(entity, from, to, cause);
        } else {
            entity.lightcone$deferred = new Deferred(last.world, last.pos, last.yaw, last.pitch, last.cause, last.flags, from);
        }
    }

    /** 延後的傳送對外掛來說已經完成，所以要用目的地判斷在哪個世界。 */
    private static Level levelOf(final Entity entity) {
        final Deferred deferred = entity.lightcone$deferred;
        return deferred == null ? entity.level() : deferred.world;
    }

    /** 整組已經離開世界，正在等目的地載入。沒有排隊的外掛時不記錄。 */
    public static void traveling(final Entity.EntityTreeNode tree, final ServerLevel world, final Vec3 pos, final AABB box, final Runnable placement) {
        if (PluginTiers.isActive()) {
            final Runnable arrive = () -> {
                load(world, box);
                if (RegionAccess.claim(world, CoordinateUtils.getChunkX(pos), CoordinateUtils.getChunkZ(pos)) && canEnter(world, pos)) {
                    place(world, pos, tree, placement);
                }
            };
            for (final Entity.EntityTreeNode node : tree.getFullTree()) {
                node.root.lightcone$arrive = arrive;
            }
        }
    }

    public static void arrived(final java.util.List<Entity.EntityTreeNode> entities) {
        for (final Entity.EntityTreeNode node : entities) {
            node.root.lightcone$arrive = null;
        }
    }

    /**
     * 對象還在前一次傳送的途中時先放到目的地。單一主執行緒的伺服器上沒有途中的狀態，前一次傳送早就完成了。
     *
     * @return 對象現在的實體；換世界時會換成新的物件
     */
    public static Entity arrive(final Entity entity) {
        final org.bukkit.craftbukkit.entity.CraftEntity bukkit = entity.getBukkitEntity();
        for (int i = 0; i < 4; ++i) {
            final Runnable arrive = bukkit.getHandleRaw().lightcone$arrive;
            if (arrive == null || !PluginContext.inPluginCode()) {
                break;
            }
            arrive.run();
        }
        return bukkit.getHandle();
    }

    /**
     * 乘坐事件都通過之後呼叫。處理函式可能已經把其中一方傳走、換到別的世界或移除，而且換區域時會換成新的物件，
     * 所以要重新取得兩者再確認一次。
     *
     * @param present 觸發事件之前，載具是不是已經在世界裡
     */
    public static boolean mount(final Entity passenger, final Entity vehicle, final boolean present, final boolean sendEventAndTriggers) {
        final org.bukkit.craftbukkit.entity.CraftEntity passengerHandle = passenger.getBukkitEntity();
        final org.bukkit.craftbukkit.entity.CraftEntity vehicleHandle = vehicle.getBukkitEntity();
        Entity rider = passengerHandle.getHandleRaw();
        if (rider.isPassenger()) {
            if (!TickThread.isTickThreadFor(rider) && !RegionAccess.claim(rider)) {
                return false;
            }
            rider.stopRiding(); // 也會觸發事件
            rider = passengerHandle.getHandleRaw();
        }
        Entity ride = vehicleHandle.getHandleRaw();
        if (rider.isRemoved() || ride.isRemoved() || rider.level() != ride.level() || levelOf(rider) != levelOf(ride) || rider.isPassenger()) {
            return false;
        }
        // 處理函式用非同步傳送把其中一方送走，還在途中。這時坐上去，抵達時會因為兩者在不同區域而不能加入世界，連同物品一起消失
        if (!rider.valid || present && !ride.valid) {
            return false;
        }
        if (!RiderRegions.canRide(rider, ride)) {
            // 只有排隊的外掛能存取別的區域
            if (!RegionAccess.claim(rider)) {
                return false;
            }
            // 核心或原生外掛發動的乘坐也會走到這裡。途中要維持在乘客的區域，不可以因為檢查載具而換回原本的區域
            final PluginContext context = PluginContext.current();
            ++context.depth;
            try {
                rider = fetch(passengerHandle.getHandleRaw(), vehicleHandle.getHandleRaw());
            } finally {
                --context.depth;
            }
            ride = vehicleHandle.getHandleRaw();
            if (rider == null || rider.isRemoved() || ride.isRemoved() || rider.isPassenger() || !RiderRegions.canRide(rider, ride)) {
                return false;
            }
        }
        RegionAccess.follow(rider); // 排隊的外掛可能把雙方一起傳到同一個別的區域
        if (rider.lightcone$leftRegion() || ride.lightcone$leftRegion()) {
            return false; // 原生外掛的處理函式把玩家傳走了。途中的玩家不在世界裡，上面的檢查分辨不出來
        }
        rider.lightcone$deferred = null; // 先傳送再乘坐，最後要在載具上
        return rider.lightcone$mount(ride, sendEventAndTriggers);
    }

    /**
     * 把乘客帶到載具旁邊。不觸發傳送事件，單一主執行緒的伺服器上也沒有這個事件。
     *
     * @return 乘客現在的實體；現在不能移動時是 {@code null}
     */
    private static Entity fetch(final Entity passenger, final Entity vehicle) {
        if (!passenger.lightcone$canLeaveChunk(true)) {
            return null;
        }
        final org.bukkit.craftbukkit.entity.CraftEntity bukkit = passenger.getBukkitEntity();
        RegionAccess.claim(vehicle);
        TickThread.ensureTickThread(passenger, "Cannot ride entity async");
        // 取得兩邊的區域時可能等待過
        if (passenger.isRemoved() || vehicle.isRemoved() || passenger.isPassenger() || passenger.level() != vehicle.level()
            || !canEnter((ServerLevel)vehicle.level(), vehicle.position())) {
            return null;
        }
        final boolean moved = passenger.teleportAsync((ServerLevel)vehicle.level(), vehicle.position(), null, null, null, PlayerTeleportEvent.TeleportCause.UNKNOWN,
            Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS | Entity.TELEPORT_FLAG_SYNC | Entity.TELEPORT_FLAG_NO_EVENT, null);
        RegionAccess.claim(vehicle);
        return moved ? bukkit.getHandleRaw() : null;
    }

    /**
     * 加入世界之前，把還沒加入的乘客移到載具上。只設定載具的位置時，乘客會加入在別的區域，之後載具更新或卸載時就會碰到不屬於自己的實體。
     *
     * <p>在同一個區段的不必移動：區域分開時區段是最小單位，兩者一定由同一個區域處理。乘客照單一主執行緒的伺服器在自己的
     * 位置觸發生成事件，載具下次更新時再帶過去。
     */
    public static void gather(final Entity vehicle) {
        if (PluginContext.inPluginCode()) {
            for (final Entity passenger : vehicle.getPassengers()) {
                if (!passenger.valid) {
                    if (!sameSection(vehicle, passenger)) {
                        passenger.setLevel(vehicle.level());
                        vehicle.positionRider(passenger);
                    }
                    gather(passenger);
                }
            }
        }
    }

    private static boolean sameSection(final Entity first, final Entity second) {
        if (first.level() != second.level()) {
            return false;
        }
        final int shift = ((ServerLevel)first.level()).regioniser.sectionChunkShift;
        return CoordinateUtils.getChunkX(first.position()) >> shift == CoordinateUtils.getChunkX(second.position()) >> shift
            && CoordinateUtils.getChunkZ(first.position()) >> shift == CoordinateUtils.getChunkZ(second.position()) >> shift;
    }

    /**
     * 排隊的外掛要求的非同步傳送。單一主執行緒的伺服器會等目前的工作做完，在下一個 tick 之前照同步傳送的規則處理；外掛常在
     * 呼叫之後才改變自己的狀態，所以目的地已經載入時也不可以當場傳送。
     *
     * @param teleport 在外掛的程式碼內執行的同步傳送
     */
    public static CompletableFuture<Boolean> async(final Entity entity, final Location to, final BooleanSupplier teleport) {
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        final Consumer<Entity> run = PluginCalls.callback((final Entity current) -> {
            try {
                result.complete(!isLeaving(current) && teleport.getAsBoolean());
            } catch (final Exception failure) {
                LOGGER.error("{} 傳送失敗", current, failure);
                result.completeExceptionally(failure);
            }
        });
        final Consumer<Entity> retired = PluginCalls.callback((final Entity gone) -> result.complete(Boolean.FALSE));
        final Runnable schedule = () -> {
            if (!entity.getBukkitEntity().taskScheduler.schedule(run, retired, 1L)) {
                // 已經不在了。外掛可能還沒接上後續動作，所以也不可以當場通知
                RegionizedServer.getInstance().addTask(() -> retired.accept(entity));
            }
        };
        // 範圍要和 whenLoaded 載入的相同。已經載入時不必繞到目的地的區域，連續呼叫的順序才會和呼叫時相同
        if (isLoaded(((CraftWorld)to.getWorld()).getHandle(), entity.getBoundingBoxAt(to.getX(), to.getY(), to.getZ()).inflate(3.0, 0.0, 3.0))) {
            schedule.run();
        } else {
            whenLoaded(entity, to, schedule, () -> retired.accept(entity));
        }
        return result;
    }

    /** 踢出的玩家要等區域處理連線時才移除。單一主執行緒的伺服器在傳送之前就會處理到。 */
    private static boolean isLeaving(final Entity entity) {
        return entity instanceof final ServerPlayer player
            && (player.hasDisconnected() || player.connection == null || player.connection.connection.handleConnectionDisconnectOnNextTick);
    }

    /**
     * 外掛要求的非同步傳送：先載入目的地，對象這段期間留在原地，載入後才觸發事件並傳送。
     *
     * @param failed 目的地的世界已經卸載
     */
    public static void whenLoaded(final Entity entity, final Location to, final Runnable next, final Runnable failed) {
        final ServerLevel world = ((CraftWorld)to.getWorld()).getHandle();
        final java.util.function.BooleanSupplier open = world.lightcone$state.unlessUnloaded(failed);
        if (world.lightcone$state.isClosed()) {
            return;
        }
        world.loadChunksForMoveAsync(entity.getBoundingBoxAt(to.getX(), to.getY(), to.getZ()), ca.spottedleaf.concurrentutil.util.Priority.HIGHER, chunks -> {
            if (open.getAsBoolean()) {
                next.run();
            }
        });
    }

    /**
     * 目的地的區塊是否可以加入實體。這條執行緒，或做到一半停下來的另一條，可能正在更新它的實體登記；這時硬放進去會被
     * 拒絕，玩家變成不在任何區塊裡，下次移動時整個伺服器會停止。必須先取得那個區域。
     */
    public static boolean canEnter(final ServerLevel world, final Vec3 pos) {
        final ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices slices =
            world.moonrise$getEntityLookup().getChunk(CoordinateUtils.getChunkX(pos), CoordinateUtils.getChunkZ(pos));
        return slices == null || !slices.isPreventingStatusUpdates();
    }

    private static void load(final ServerLevel world, final AABB box) {
        for (int z = Mth.floor(box.minZ) >> 4; z <= Mth.floor(box.maxZ) >> 4; ++z) {
            for (int x = Mth.floor(box.minX) >> 4; x <= Mth.floor(box.maxX) >> 4; ++x) {
                world.getChunk(x, z);
            }
        }
    }

    private static boolean isLoaded(final ServerLevel world, final AABB box) {
        for (int z = Mth.floor(box.minZ) >> 4; z <= Mth.floor(box.maxZ) >> 4; ++z) {
            for (int x = Mth.floor(box.minX) >> 4; x <= Mth.floor(box.maxX) >> 4; ++x) {
                if (world.getChunkIfLoaded(x, z) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean teleport(final Entity entity, final Location planned, final PlayerTeleportEvent.TeleportCause cause, final Set<Relative> relatives) {
        if (!entity.isAlive() || !entity.valid) {
            return false;
        }
        final org.bukkit.craftbukkit.entity.CraftEntity handle = entity.getBukkitEntity();
        final Location from = CanvasEvents.wantsTeleports() ? handle.getLocation() : null;
        final Location to = from == null ? planned : CanvasEvents.beforeTeleport(entity, from, planned, cause);
        if (to == null) {
            return false;
        }
        if (from != null) {
            TickThread.ensureTickThread(entity, "Cannot teleport entity");
            if (!entity.isAlive() || !entity.valid) {
                return false;
            }
        }
        final Location target;
        if (entity instanceof final ServerPlayer player) {
            if (player.isSleeping()) {
                player.stopSleepInBed(true, false);
            }
            final Player bukkit = player.getBukkitEntity();
            final PlayerTeleportEvent event = new PlayerTeleportEvent(bukkit, bukkit.getLocation(), to.clone(), cause, apiFlags(relatives));
            if (!CanvasEvents.call(event, CanvasEvents.TELEPORT) || event.getTo() == null) {
                return false;
            }
            target = event.getTo();
        } else {
            final EntityTeleportEvent event = CanvasEvents.expect(EntityTeleportEvent.class, CanvasEvents.TELEPORT,
                () -> CraftEventFactory.callEntityTeleportEvent(entity, to.clone()));
            if (event.isCancelled() || event.getTo() == null) {
                return false;
            }
            target = event.getTo();
        }
        TickThread.ensureTickThread(entity, "Cannot teleport entity");
        if (entity.isPassenger()) {
            if (entity instanceof ServerPlayer && LightConeConfig.get().plugins.paperTeleports()) {
                entity.removeVehicle(); // stopRiding 會先把玩家移到載具旁邊，並多觸發一次傳送事件
            } else {
                entity.stopRiding();
            }
        }
        final Vec3 movement = entity.getDeltaMovement();
        final Vec3 velocity = new Vec3(
            relatives.contains(Relative.DELTA_X) ? movement.x : 0.0,
            relatives.contains(Relative.DELTA_Y) ? movement.y : 0.0,
            relatives.contains(Relative.DELTA_Z) ? movement.z : 0.0
        );
        final boolean done = move(entity, ((CraftWorld)target.getWorld()).getHandle(), new Vec3(target.getX(), target.getY(), target.getZ()),
            target.getYaw(), target.getPitch(), velocity, cause, TravelEvents.keepVelocity(relatives));
        if (done) {
            arrived(handle, from, target, cause);
        }
        return done;
    }

    /**
     * 先載入目的地、停住那裡的區域，再整組移過去。不觸發傳送事件，由呼叫者負責。
     *
     * @param yaw 不改變時是 {@code null}，{@code pitch} 與 {@code velocity} 也一樣
     */
    static boolean move(
        final Entity entity, final ServerLevel world, final Vec3 pos, final Float yaw, final Float pitch, final Vec3 velocity,
        final PlayerTeleportEvent.TeleportCause cause, final long extraFlags
    ) {
        if (((ca.spottedleaf.moonrise.patches.chunk_system.entity.ChunkSystemEntity)entity).moonrise$isUpdatingSectionStatus()) {
            return true; // 實體自己正在加入或移出區塊。Paper 這時也留在原處並回傳 true
        }
        if (world.lightcone$state.isClosed()) {
            return false;
        }
        final AABB box = entity.getBoundingBoxAt(pos.x, pos.y, pos.z);
        // 正在更新實體登記時不能載入區塊
        final boolean blocked = world.moonrise$getChunkTaskScheduler().chunkHolderManager.lightcone$ticketUpdatesBlocked() && !isLoaded(world, box);
        if (!blocked) {
            load(world, box);
        }
        // 移出世界之後不可以再等待，否則這段期間執行的其他外掛會看到不在任何世界裡的對象
        if (!RegionAccess.claim(world, CoordinateUtils.getChunkX(pos), CoordinateUtils.getChunkZ(pos))) {
            return false;
        }
        // 載入區塊時可能換了目前區域，也可能觸發其他外掛
        TickThread.ensureTickThread(entity, "Cannot teleport entity");
        if (!entity.isAlive() || !entity.valid) {
            return false;
        }
        if (entity instanceof ServerPlayer && entity.level() != world && entity.isVehicle()) {
            // 玩家換世界時，乘客會留在原本的世界
            entity.ejectPassengers();
            TickThread.ensureTickThread(entity, "Cannot teleport entity");
            if (!entity.isAlive() || !entity.valid) {
                return false;
            }
        }
        final long flags = extraFlags | Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS;
        if (blocked || !entity.lightcone$canLeaveChunk(true) || !canEnter(world, pos)) {
            return defer(entity, world, pos, yaw, pitch, velocity, cause, flags);
        }
        final boolean done = SharedInventories.teleportNow(entity,
            () -> entity.teleportAsync(world, pos, yaw, pitch, velocity, cause, flags | Entity.TELEPORT_FLAG_SYNC, null));
        if (done && entity instanceof final ServerPlayer player && player.lightcone$departure != null) {
            RegionAccess.departedHere(player);
        }
        return done;
    }

    /**
     * 把已經移出原本區域的對象放到目的地。目的地的區塊必須已經載入。
     *
     * <p>丟出例外時，對象也一定完整屬於某個區域。只放到一半的話，玩家的連線與實體會分屬兩個區域，兩邊都會停止運作。
     */
    public static void place(final ServerLevel world, final Vec3 pos, final Entity.EntityTreeNode tree, final Runnable placement) {
        final int chunkX = CoordinateUtils.getChunkX(pos);
        final int chunkZ = CoordinateUtils.getChunkZ(pos);
        final boolean[] started = {false};
        try {
            RegionAccess.visit(world, chunkX, chunkZ, () -> {
                started[0] = true;
                try {
                    placement.run();
                } catch (final Throwable thrown) {
                    settle(world, pos, tree);
                    throw thrown;
                }
                return null;
            });
        } catch (final RuntimeException thrown) {
            if (started[0]) {
                throw thrown;
            }
            // 對象已經不在任何區域，不能放棄。改成由目的地的區域放下，和非同步傳送一樣
            LOGGER.warn("現在不能取得傳送的目的地，改由那個區域放下：{}", tree.root, thrown);
            traveling(tree, world, pos, tree.root.getBoundingBox(), placement);
            io.papermc.paper.threadedregions.RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, chunkX, chunkZ, () -> placeHere(world, pos, tree, placement, null));
        }
    }

    /**
     * 由目的地的區域放下。途中碰到別的區域時收拾到完整屬於這裡為止，等待結果的外掛會收到失敗。
     *
     * @param complete 傳送完成時的收尾；{@code null} 代表沒有
     */
    public static void placeHere(
        final ServerLevel world, final Vec3 pos, final Entity.EntityTreeNode tree, final Runnable placement, final java.util.function.Consumer<Entity> complete
    ) {
        lightcone.region.NotOwnedException.orElse(placement, () -> {
            settle(world, pos, tree);
            lightcone.event.TravelEvents.failed(complete);
        });
    }

    /**
     * 放下的途中丟出例外，不知道做到哪一步。全部清掉之後重新加入目的地；用戶端可能少收到封包，所以玩家要重新連線，
     * 位置與物品都照常儲存。
     */
    private static void settle(final ServerLevel world, final Vec3 pos, final Entity.EntityTreeNode tree) {
        for (final Entity.EntityTreeNode node : tree.getFullTree()) {
            final Entity entity = node.root;
            final ServerPlayer player = entity instanceof final ServerPlayer found ? found : null;
            if (entity.isRemoved() ? player == null || entity.getRemovalReason() != Entity.RemovalReason.CHANGED_DIMENSION
                : player == null && !entity.hasNullCallback()) {
                ForeignMoves.settle(entity);
                continue; // 已經放好，或途中被外掛移除
            }
            try {
                ForeignMoves.hold(entity); // 不一定做到開始抵達的那一步
                world.moonrise$getEntityLookup().abandonForPlacement(entity, pos);
                entity.unsetRemoved();
                world.addDuringTeleport(entity);
                if (player != null) {
                    world.getCurrentWorldData().addConnection(player);
                }
            } catch (final Throwable again) {
                LOGGER.error("傳送失敗之後也不能重新加入世界：{}", entity, again);
            }
            if (player != null) {
                LOGGER.error("{} 傳送到 {} 時失敗，已中斷連線", player.getPlainTextName(), pos);
                player.connection.connection.disconnect(net.minecraft.network.chat.Component.literal("Teleport failed, please reconnect"));
            }
        }
    }

    private static Set<TeleportFlag.Relative> apiFlags(final Set<Relative> relatives) {
        final Set<TeleportFlag.Relative> flags = new java.util.HashSet<>();
        for (final Relative relative : relatives) {
            final TeleportFlag.Relative flag = org.bukkit.craftbukkit.entity.CraftEntity.deltaRelativeToAPI(relative);
            if (flag != null) {
                flags.add(flag);
            }
        }
        return flags;
    }
}
