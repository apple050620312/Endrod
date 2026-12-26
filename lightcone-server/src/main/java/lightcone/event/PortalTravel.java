package lightcone.event;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.CoordinateUtils;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import lightcone.plugin.ActionHold;
import lightcone.plugin.PluginTeleports;
import lightcone.plugin.PluginTiers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.BlockUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EndGatewayBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.EndPlatformFeature;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.craftbukkit.event.PortalEventResult;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityPortalExitEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.PortalCreateEvent;

/**
 * 有外掛監聽時的傳送門流程。
 *
 * <p>原本的流程先把對象移出世界，再到目的地找門，途中沒有地方可以取消。這裡在對象離開之前觸發事件，取消時不需要
 * 還原任何狀態。地獄門要先在目的地找到門才知道座標，這段期間對象留在原地。進入終界與通過折躍門的座標不必找，
 * 當下就離開：等待期間對象會繼續移動，掉進終界門下方的岩漿，或讓投射物先撞上別的東西。
 *
 * <p>回傳值都是「對象已經離開目前區域」，tick 迴圈用它決定要不要繼續。
 */
public final class PortalTravel {

    /** 正在目的地找門。之後的任何傳送都會取消它。 */
    private static final class Search {}

    /** 進門時的狀態。之後的步驟可能在別的區域執行，不能再讀取對象。 */
    private record Entry(PortalProcessor portal, Direction.Axis axis, Vec3 offset, EntityDimensions size) {}

    /** 原本的流程用正數當票券代號，這裡用負數才不會互相移除。 */
    private static final AtomicLong TICKET_ID = new AtomicLong();

    private PortalTravel() {}

    /**
     * 只看這組實體會觸發的事件，所以外掛只監聽玩家的事件時，其他實體仍走原本的流程。原本的流程在尋找目的地期間會先把
     * 實體移出世界，排隊的外掛這時就不能操作它，所以有排隊的外掛時一律使用這裡的流程。
     */
    public static boolean wanted(final Entity entity) {
        if (PluginTiers.isActive() || TravelEvents.heard(EntityPortalReadyEvent.getHandlerList()) || TravelEvents.heard(PortalCreateEvent.getHandlerList()) || heard(entity)) {
            return true;
        }
        for (final Entity passenger : entity.getIndirectPassengers()) {
            if (heard(passenger)) {
                return true;
            }
        }
        return false;
    }

    private static boolean heard(final Entity entity) {
        return entity instanceof ServerPlayer
            ? TravelEvents.heard(PlayerPortalEvent.getHandlerList())
                || TravelEvents.heard(PlayerTeleportEvent.getHandlerList())
                || TravelEvents.heard(PlayerRespawnEvent.getHandlerList())
            : TravelEvents.heard(EntityPortalEvent.getHandlerList())
                || TravelEvents.heard(EntityPortalExitEvent.getHandlerList())
                || TravelEvents.heard(EntityTeleportEvent.getHandlerList());
    }

    // ───── 地獄門 ─────

    public static boolean nether(final Entity entity, final BlockPos portalPos) {
        if (entity.lightcone$travel != null || !entity.canPortalAsync(null, true)) {
            return false;
        }
        if (movedWhileHolding(entity)) {
            return hasLeft(entity);
        }
        final ServerLevel origin = (ServerLevel)entity.level();
        final Entry entry = netherEntry(entity, origin, portalPos);
        final ServerLevel usual = origin.getServer().getLevel(origin.getTypeKey() == LevelStem.NETHER ? Level.OVERWORLD : Level.NETHER);
        final ServerLevel aimed = usual == null ? null : CanvasEvents.beforePortal(entity, usual, PortalType.NETHER);
        if (aimed == null && usual != null) {
            return hasLeft(entity);
        }
        final EntityPortalReadyEvent ready = new EntityPortalReadyEvent(entity.getBukkitEntity(), aimed == null ? null : aimed.getWorld(), PortalType.NETHER);
        if (!CanvasEvents.call(ready, CanvasEvents.PORTAL)) {
            entity.portalProcess = null;
            return hasLeft(entity);
        }
        if (ready.getTargetWorld() == null) {
            return hasLeft(entity);
        }
        final ServerLevel destination = ((CraftWorld)ready.getTargetWorld()).getHandle();
        if (destination.lightcone$state.isClosed()) {
            return hasLeft(entity);
        }
        return proceed(entity, current -> chooseNether(current, destination, entry));
    }

    private static Entry netherEntry(final Entity entity, final ServerLevel origin, final BlockPos portalPos) {
        final BlockState state = origin.getBlockState(portalPos);
        final EntityDimensions size = entity.getDimensions(entity.getPose());
        if (!state.hasProperty(BlockStateProperties.HORIZONTAL_AXIS)) {
            return new Entry(entity.portalProcess, Direction.Axis.X, new Vec3(0.5, 0.0, 0.0), size);
        }
        final Direction.Axis axis = state.getValue(BlockStateProperties.HORIZONTAL_AXIS);
        final BlockUtil.FoundRectangle area = BlockUtil.getLargestRectangleAround(
            portalPos, axis, 21, Direction.Axis.Y, 21, pos -> origin.getBlockStateFromEmptyChunkIfLoaded(pos) == state);
        return new Entry(entity.portalProcess, axis, entity.getRelativePortalPosition(axis, area), size);
    }

    private static void chooseNether(final Entity entity, final ServerLevel destination, final Entry entry) {
        final ServerLevel origin = (ServerLevel)entity.level();
        final double scale = DimensionType.getTeleportationScale(origin.dimensionType(), destination.dimensionType());
        final BlockPos exit = destination.getWorldBorder().clampToBounds(entity.getX() * scale, entity.getY(), entity.getZ() * scale);
        int searchRadius = destination.paperConfig().environment.portalSearchRadius;
        if (origin.paperConfig().environment.portalSearchVanillaDimensionScaling && destination.getTypeKey() == LevelStem.NETHER) {
            searchRadius = (int)(searchRadius / destination.dimensionType().coordinateScale());
        }
        final PortalEventResult result = CraftEventFactory.handlePortalEvents(
            entity, CraftLocation.toBukkit(exit, destination), PortalType.NETHER, searchRadius, destination.paperConfig().environment.portalCreateRadius);
        if (result != null) {
            proceed(entity, current -> searchNether(current, result, entry));
        }
    }

    private static void searchNether(final Entity entity, final PortalEventResult result, final Entry entry) {
        final ServerLevel world = ((CraftWorld)result.to().getWorld()).getHandle();
        if (world.lightcone$state.isClosed()) {
            return;
        }
        final BlockPos target = world.getWorldBorder().clampToBounds(result.to().getX(), result.to().getY(), result.to().getZ());
        final boolean stay = entity.level().lightcone$settings.stayWithoutPortal;
        final Search search = new Search();
        entity.lightcone$travel = search;
        final BooleanSupplier open = unlessUnloaded(world, entity, search);
        final Consumer<BlockUtil.FoundRectangle> found = portal -> {
            if (!open.getAsBoolean()) {
                return;
            }
            final TeleportTransition.PostTeleportTransition after = TeleportTransition.PLAY_PORTAL_SOUND.then(TeleportTransition.PLACE_PORTAL_TICKET);
            final TeleportTransition transition;
            if (portal != null) {
                transition = NetherPortalBlock.createDimensionTransition(world, portal, entry.axis(), entry.offset(), null, entry.size(), after);
            } else {
                transition = stay ? null : new TeleportTransition(world, Vec3.atCenterOf(target), Vec3.ZERO, 90.0F, 0.0F, after);
            }
            back(entity, search, current -> {
                current.lightcone$travel = null;
                if (transition != null) {
                    arrive(current, transition, entry.portal(), Entity.TELEPORT_FLAG_PORTAL, null, CanvasEvents.afterPortal(current, PortalType.NETHER));
                }
            }, () -> {});
        };
        final boolean create = result.canCreatePortal() && !(stay && entity.isSpectator());
        // 多載入 32 格，量門框大小時才不會再載入區塊
        world.moonrise$loadChunksAsync(target, result.searchRadius() + 32, ChunkStatus.EMPTY, Priority.HIGH, chunks -> {
            final BlockUtil.FoundRectangle portal = NetherPortalBlock.findPortalAround(world, target, world.getWorldBorder(), result.searchRadius());
            if (portal != null || !create) {
                found.accept(portal);
                return;
            }
            final Long ticket = TICKET_ID.decrementAndGet();
            final ChunkHolderManager holders = world.moonrise$getChunkTaskScheduler().chunkHolderManager;
            for (final ChunkAccess chunk : chunks) {
                holders.addTicketAtLevel(TicketType.NETHER_PORTAL_DOUBLE_CHECK, chunk.getPos(), ChunkHolderManager.MAX_TICKET_LEVEL, ticket);
            }
            world.moonrise$loadChunksAsync(target, result.createRadius() + 32, Priority.HIGH, loaded -> {
                for (final ChunkAccess chunk : chunks) {
                    holders.removeTicketAtLevel(TicketType.NETHER_PORTAL_DOUBLE_CHECK, chunk.getPos(), ChunkHolderManager.MAX_TICKET_LEVEL, ticket);
                }
                ActionHold.beforeAction(ActionHold.ANY); // 蓋門會先列出要換掉的方塊、觸發事件，再換掉
                // 載入期間可能有別的對象先蓋好了
                final BlockUtil.FoundRectangle other = NetherPortalBlock.findPortalAround(world, target, world.getWorldBorder(), result.searchRadius());
                found.accept(other != null ? other : world.getPortalForcer().createPortal(target, entry.axis(), entity, result.createRadius()).orElse(null));
            });
        });
    }

    // ───── 終界門 ─────

    public static boolean end(final Entity entity) {
        if (entity.lightcone$travel != null || !entity.canPortalAsync(null, true)) {
            return false;
        }
        if (movedWhileHolding(entity)) {
            return hasLeft(entity);
        }
        final ServerLevel origin = (ServerLevel)entity.level();
        if (origin.getTypeKey() != LevelStem.END) {
            chooseWorld(entity, origin.getServer().getLevel(Level.END), null);
        } else if (entity instanceof final ServerPlayer player) {
            leaveEnd(player);
        } else {
            final LevelData.RespawnData respawn = origin.getRespawnData();
            chooseWorld(entity, origin.getServer().getLevel(respawn.dimension()), respawn);
        }
        return hasLeft(entity);
    }

    /** @param respawn 離開終界時要回到的地方；進入終界時是 {@code null} */
    private static void chooseWorld(final Entity entity, final ServerLevel usual, final LevelData.RespawnData respawn) {
        final ServerLevel destination = usual == null ? null : CanvasEvents.beforePortal(entity, usual, PortalType.ENDER);
        if (destination == null) {
            return;
        }
        if (destination == usual) {
            if (respawn == null) {
                enterEnd(entity, destination);
            } else {
                leaveEnd(entity, destination, respawn);
            }
        } else if (destination.getTypeKey() != LevelStem.END) {
            leaveEnd(entity, destination, destination.getRespawnData());
        } else if (destination == destination.getServer().getLevel(Level.END)) {
            enterEnd(entity, destination);
        } else {
            enterOtherEnd(entity, destination);
        }
    }

    /** 外掛改到自己建立的終界。離開時只有原版的終界會建立平台，所以先建好才離開。 */
    private static void enterOtherEnd(final Entity entity, final ServerLevel destination) {
        final Search search = new Search();
        entity.lightcone$travel = search;
        final BooleanSupplier open = unlessUnloaded(destination, entity, search);
        destination.moonrise$loadChunksAsync(ServerLevel.END_SPAWN_POINT, 16, Priority.HIGH, chunks -> {
            if (!open.getAsBoolean()) {
                return;
            }
            ActionHold.beforeAction(ActionHold.ANY); // 會先列出要換掉的方塊、觸發事件，再換掉
            EndPlatformFeature.createEndPlatform(destination, ServerLevel.END_SPAWN_POINT.below(), true, null);
            back(entity, search, current -> {
                current.lightcone$travel = null;
                enterEnd(current, destination);
            }, () -> {});
        });
    }

    private static void enterEnd(final Entity entity, final ServerLevel destination) {
        final Vec3 spawn = Vec3.atBottomCenterOf(ServerLevel.END_SPAWN_POINT);
        chooseEnd(entity, CraftLocation.toBukkit(
            entity instanceof ServerPlayer ? spawn.subtract(0.0, 1.0, 0.0) : spawn, destination, Direction.WEST.toYRot(), entity.getXRot()),
            entity.portalProcess, Entity.TELEPORT_FLAG_END_PLATFORM);
    }

    /**
     * 已經離開原本的世界，放進終界之前先重建平台。{@code next} 在終界的區域執行。
     *
     * <p>平台建好之前仍登記在原本的位置。這段期間關閉伺服器會放回原本的世界，不會存在還沒有平台的虛空。
     */
    public static void buildPlatform(
        final Entity.EntityTreeNode travelers, final ServerLevel origin, final Vec3 from, final ServerLevel end, final Runnable next
    ) {
        visit(travelers, origin, from, end, ServerLevel.END_SPAWN_POINT,
            () -> EndPlatformFeature.createEndPlatform(end, ServerLevel.END_SPAWN_POINT.below(), true, travelers.root), next);
    }

    /**
     * 已經離開原本的世界，放進目的地之前先到那裡做一件事。{@code work} 與 {@code next} 都在目的地的區域執行。
     *
     * @param work 關閉伺服器時對象已經放回原本的世界，仍會執行
     */
    static void visit(
        final Entity.EntityTreeNode travelers, final ServerLevel origin, final Vec3 from, final ServerLevel destination, final BlockPos center,
        final Runnable work, final Runnable next
    ) {
        final ChunkPos chunk = new ChunkPos(CoordinateUtils.getChunkX(from), CoordinateUtils.getChunkZ(from));
        final ChunkHolderManager holders = origin.moonrise$getChunkTaskScheduler().chunkHolderManager;
        final Long ticket = TICKET_ID.decrementAndGet();
        // 關閉伺服器時由原本的區域放回，所以等待期間要留住它
        holders.addTicketAtLevel(TicketType.TELEPORT_HOLD_TICKET, chunk, ChunkHolderManager.MAX_TICKET_LEVEL, ticket);
        final ServerLevel.PendingTeleport waiting = new ServerLevel.PendingTeleport(travelers, from);
        travelers.lightcone$depart(from);
        origin.pushPendingTeleport(waiting);
        final java.util.concurrent.atomic.AtomicBoolean started = new java.util.concurrent.atomic.AtomicBoolean();
        final Runnable enter = () -> {
            // 會先列出要換掉的方塊、觸發事件，再換掉。等待期間排隊的外掛可能先完成這次傳送，所以要在判斷之前取得
            ActionHold.beforeAction(ActionHold.ANY);
            if (!started.compareAndSet(false, true)) {
                return; // 排隊的外掛已經先完成這次傳送
            }
            work.run();
            if (!origin.removePendingTeleport(waiting)) {
                return; // 關閉伺服器時已經放回原本的世界
            }
            holders.removeTicketAtLevel(TicketType.TELEPORT_HOLD_TICKET, chunk, ChunkHolderManager.MAX_TICKET_LEVEL, ticket);
            travelers.lightcone$arrive();
            PluginTeleports.arrived(travelers.getFullTree());
            next.run();
        };
        PluginTeleports.traveling(travelers, destination, Vec3.atCenterOf(center), new AABB(center).inflate(16.0), enter);
        destination.moonrise$loadChunksAsync(center, 16, Priority.HIGH, destination.lightcone$state.arriving(chunks -> enter.run()));
    }

    private static void leaveEnd(final Entity entity, final ServerLevel destination, final LevelData.RespawnData respawn) {
        final Search search = new Search();
        final PortalProcessor portal = entity.portalProcess;
        entity.lightcone$travel = search;
        final BooleanSupplier open = unlessUnloaded(destination, entity, search);
        destination.moonrise$loadChunksAsync(respawn.pos(), 0, Priority.HIGH, chunks -> {
            if (!open.getAsBoolean()) {
                return;
            }
            final Vec3 spawn = Vec3.atBottomCenterOf(destination.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, respawn.pos()));
            back(entity, search, current -> {
                current.lightcone$travel = null;
                chooseEnd(current, CraftLocation.toBukkit(
                    spawn, destination, current.getYRot() + respawn.yaw(), current.getXRot() + respawn.pitch()), portal, 0L);
            }, () -> {});
        });
    }

    private static void chooseEnd(final Entity entity, final Location exit, final PortalProcessor portal, final long teleportFlags) {
        if (!entity.canPortalAsync(null, true)) {
            return;
        }
        final PortalEventResult result = CraftEventFactory.handlePortalEvents(entity, exit, PortalType.ENDER, 0, 0);
        if (result == null) {
            return;
        }
        final Location to = result.to();
        proceed(entity, current -> arrive(current, new TeleportTransition(
            ((CraftWorld)to.getWorld()).getHandle(), CraftLocation.toVec3(to), Vec3.ZERO, to.getYaw(), to.getPitch(), Relative.DELTA,
            TeleportTransition.PLAY_PORTAL_SOUND.then(TeleportTransition.PLACE_PORTAL_TICKET)
        ).withCause(PlayerTeleportEvent.TeleportCause.END_PORTAL), portal, teleportFlags | Entity.TELEPORT_FLAG_PORTAL, null, CanvasEvents.afterPortal(current, PortalType.ENDER)));
    }

    /**
     * 片尾是不是關閉，關閉時離開終界的玩家都當成看過。片尾只在原版的終界播放，所以只看那個世界的設定：
     * 從外掛建立的終界離開時，還沒看過的玩家不可以記成看過。
     */
    public static boolean creditsOff(final ServerPlayer player) {
        final ServerLevel end = player.level().getServer().getLevel(Level.END);
        return !(end == null ? player.level() : end).lightcone$settings.endCredits;
    }

    /**
     * 由 Canvas 的外掛決定要不要播放片尾。
     *
     * @return 不必再繼續：已經開始播放，或處理函式讓玩家不能再過門
     */
    public static boolean showCredits(final ServerPlayer player) {
        if (!CanvasEvents.wantsCredits() || player.lightcone$travel != null) {
            return false;
        }
        if (movedWhileHolding(player)) {
            return true; // 移出世界之前不可以有別的外掛執行
        }
        final ServerLevel level = player.level();
        final boolean disabled = level.paperConfig().misc.disableEndCredits;
        final boolean show = CanvasEvents.credits(
            player, level.dimension() == Level.END && level.lightcone$settings.endCredits && !player.seenCredits && !disabled);
        if (!TravelEvents.intact(player) || player.level() != level || !player.canPortalAsync(null, false)) {
            return true;
        }
        if (show) {
            player.showEndCredits();
        } else if (disabled) {
            player.seenCredits = true;
        }
        return show;
    }

    /** 玩家離開終界是回到重生點，觸發的是重生事件，不是傳送門事件。 */
    private static void leaveEnd(final ServerPlayer player) {
        final Search search = new Search();
        final PortalProcessor portal = player.portalProcess;
        player.lightcone$travel = search;
        RespawnEvents.locate(player, false, spot -> back(player, search, entity -> {
            final ServerPlayer current = (ServerPlayer)entity;
            current.lightcone$travel = null;
            if (!current.canPortalAsync(null, true)) {
                spot.release();
                return;
            }
            final Location to = RespawnEvents.fire(current, spot, PlayerRespawnEvent.RespawnReason.END_PORTAL);
            if (to == null) {
                return;
            }
            if (creditsOff(current)) {
                current.seenCredits = true;
            }
            if (CanvasEvents.wantsRespawns()) {
                proceed(current, moved -> RespawnEvents.leaveEnd((ServerPlayer)moved, to, spot));
                return;
            }
            if (spot.missingBlock()) {
                current.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.NO_RESPAWN_BLOCK_AVAILABLE, 0.0F));
            }
            proceed(current, moved -> arrive(moved, new TeleportTransition(
                ((CraftWorld)to.getWorld()).getHandle(), CraftLocation.toVec3(to), Vec3.ZERO, to.getYaw(), to.getPitch(), TeleportTransition.DO_NOTHING
            ), portal, Entity.TELEPORT_FLAG_PORTAL, null, null));
        }, spot::release));
    }

    // ───── 終界閘道 ─────

    /** Canvas 把折躍門當成一般的傳送，不觸發傳送門事件。 */
    public static boolean gateway(final Entity entity, final ServerLevel world, final BlockPos exit, final boolean exact) {
        if (entity.lightcone$travel != null) {
            return false;
        }
        if (movedWhileHolding(entity)) {
            return hasLeft(entity);
        }
        // 出口周圍已經載入才能先算出落點，否則和原本的流程一樣，到了再調整
        final int minX = exit.getX() - 16 >> 4, minZ = exit.getZ() - 16 >> 4, maxX = exit.getX() + 16 >> 4, maxZ = exit.getZ() + 16 >> 4;
        final boolean known = exact || TickThread.isTickThreadFor(world, minX, minZ, maxX, maxZ) && world.moonrise$areChunksLoaded(minX, minZ, maxX, maxZ);
        final Vec3 pos = TheEndGatewayBlockEntity.lightcone$arrival(world, exact || !known ? exit : TheEndGatewayBlockEntity.findExitPosition(world, exit));
        arrive(entity, EndGatewayBlock.getTeleportTransition(world, entity, pos), entity.portalProcess, 0L, known ? null : teleported -> {
            if (teleported.level() != world || !teleported.position().equals(pos)) {
                return; // 事件改了目的地
            }
            final Vec3 adjusted = TheEndGatewayBlockEntity.lightcone$arrival(world, TheEndGatewayBlockEntity.findExitPosition(world, exit));
            if (teleported instanceof final ServerPlayer player) {
                TravelEvents.sendPosition(player, adjusted, 0L); // teleportTo() 會再觸發一次傳送事件
            } else {
                teleported.teleportTo(adjusted.x, adjusted.y, adjusted.z);
            }
        }, null);
        return hasLeft(entity);
    }

    // ───── 共用 ─────

    /** 目的地先被卸載時不會有結果，要放棄尋找，對象才能再進門。這時所有區域都停住，可以直接存取對象。 */
    private static BooleanSupplier unlessUnloaded(final ServerLevel destination, final Entity entity, final Search search) {
        return destination.lightcone$state.unlessUnloaded(() -> {
            final Entity current = entity.getBukkitEntity().getHandleRaw();
            if (current.lightcone$travel == search) {
                current.lightcone$travel = null;
            }
        });
    }

    /**
     * 開始之前先取得外掛權杖，之後觸發的事件之間不會有別的外掛執行。
     *
     * @return 等待期間對象已經離開原地，不可以再從這個門出發；還站在門裡時，下一個 tick 會重新進門
     */
    private static boolean movedWhileHolding(final Entity entity) {
        final Vec3 before = entity.position();
        final ServerLevel world = (ServerLevel)entity.level();
        return ActionHold.beforeAction(ActionHold.ANY)
            && (!TravelEvents.intact(entity) || !entity.isAlive() || entity.level() != world || !entity.position().equals(before)
                || entity.lightcone$travel != null || !entity.canPortalAsync(null, true));
    }

    private static void arrive(
        final Entity entity, final TeleportTransition transition, final PortalProcessor portal, final long teleportFlags, final Consumer<Entity> adjust,
        final Consumer<Entity> after
    ) {
        final ServerLevel origin = (ServerLevel)entity.level();
        final ServerLevel destination = transition.newLevel();
        if (destination.lightcone$state.isClosed() || !entity.canPortalAsync(destination, true) || !origin.isAllowedToEnterPortal(destination) || origin != destination && !entity.canTeleport(origin, destination)) {
            return;
        }
        if (entity instanceof final ServerPlayer player && origin.getTypeKey() == LevelStem.OVERWORLD && destination.getTypeKey() == LevelStem.NETHER) {
            player.enteredNetherPosition = player.position();
        }
        // 找門可能花了很久，重新計時才不會一到就被送回來
        entity.setPortalCooldown();
        for (final Entity passenger : entity.getIndirectPassengers()) {
            passenger.setPortalCooldown();
        }
        final PositionMoveRotation move = PositionMoveRotation.calculateAbsolute(
            PositionMoveRotation.of(entity), PositionMoveRotation.of(transition), transition.relatives());
        TravelEvents.teleport(entity, destination, move.position(), move.yRot(), move.xRot(), move.deltaMovement(), transition.cause(),
            Entity.TELEPORT_FLAG_LOAD_CHUNK | Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS | teleportFlags,
            teleported -> {
                if (adjust != null) {
                    adjust.accept(teleported);
                }
                if (teleported instanceof ServerPlayer) {
                    teleported.portalProcess = null;
                }
                transition.postTeleportTransition().onTransition(teleported);
                if (after != null) {
                    after.accept(teleported);
                }
            }, portal);
    }

    /** 從目的地的區域回到對象所在的區域。這段期間對象傳送走、死亡後重生或離開世界，就改執行 {@code dropped}。 */
    static void back(final Entity entity, final Object travel, final Consumer<Entity> next, final Runnable dropped) {
        back(entity, travel, next, dropped, 5);
    }

    /** @param moves 等待期間最多可以跟著對象換幾次區域，超過就不先取得權杖，直接繼續 */
    private static void back(final Entity entity, final Object travel, final Consumer<Entity> next, final Runnable dropped, final int moves) {
        final boolean scheduled = entity.getBukkitEntity().taskScheduler.schedule((final Entity current) -> {
            final boolean waited = moves > 0 && current.lightcone$travel == travel && ActionHold.beforeUnit(ActionHold.ANY);
            final boolean moved = waited && !TravelEvents.intact(current);
            if (current.lightcone$travel != travel || waited && current.isRemoved()) {
                dropped.run();
            } else if (moved) {
                back(current, travel, next, dropped, moves - 1); // 等待期間搬到別的區域，由那裡繼續
            } else {
                next.accept(current);
            }
        }, (final Entity retired) -> dropped.run(), 1L);
        if (!scheduled) {
            dropped.run();
        }
    }

    private static boolean proceed(final Entity entity, final Consumer<Entity> next) {
        if (entity.isAlive() && TravelEvents.intact(entity)) {
            next.accept(entity);
        }
        return hasLeft(entity);
    }

    private static boolean hasLeft(final Entity entity) {
        return entity.isRemoved() || !TickThread.isTickThreadFor(entity);
    }
}
