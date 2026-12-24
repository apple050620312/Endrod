package lightcone.event;

import ca.spottedleaf.concurrentutil.completable.CallbackCompletable;
import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import lightcone.plugin.ActionHold;
import lightcone.plugin.PluginContext;
import lightcone.plugin.PluginTeleports;
import lightcone.plugin.PluginTiers;
import lightcone.plugin.RegionAccess;
import lightcone.world.EndCredits;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * 有外掛監聽時的重生流程：先找重生點，回到玩家所在的區域觸發事件，最後才移出世界。
 * 原本的流程一開始就把玩家移出世界並補滿狀態，那時觸發事件會看到已經活著、又不在任何世界裡的玩家。
 */
public final class RespawnEvents {

    /** @param charge 已經扣掉的重生錨電量；沒有扣時是 {@code null} */
    record Spot(Location location, boolean bed, boolean anchorSpawn, boolean missingBlock, Charge charge) {

        /** 這次沒有用到重生點。 */
        void release() {
            if (this.charge != null) {
                this.charge.giveBack();
            }
        }
    }

    /** 找到重生錨時就先扣電量，否則只剩一格時，同時重生的兩個玩家都會用到它。 */
    static final class Charge {
        private final ServerLevel world;
        private final BlockPos pos;
        private final AtomicBoolean settled = new AtomicBoolean();
        private final AtomicBoolean returned = new AtomicBoolean();

        Charge(final ServerLevel world, final BlockPos pos) {
            this.world = world;
            this.pos = pos;
        }

        void keep() {
            this.settled.set(true);
        }

        void giveBack() {
            if (this.settled.compareAndSet(false, true)) {
                this.refund();
            }
        }

        /** 決定使用之後，外掛又把重生點改到別的地方。 */
        void refund() {
            this.settled.set(true);
            if (!this.returned.compareAndSet(false, true) || this.world.lightcone$state.isClosed()) {
                return;
            }
            final Runnable add = () -> {
                // 這段期間重生錨可能被挖掉或換成別的方塊
                final BlockState state = this.world.getBlockState(this.pos);
                if (state.getBlock() instanceof RespawnAnchorBlock && state.getValue(RespawnAnchorBlock.CHARGE) < RespawnAnchorBlock.MAX_CHARGES) {
                    this.world.setBlockAndUpdate(this.pos, state.setValue(RespawnAnchorBlock.CHARGE, state.getValue(RespawnAnchorBlock.CHARGE) + 1));
                }
            };
            if (PluginContext.inPluginCode()) {
                RegionAccess.visit(this.world, this.pos.getX() >> 4, this.pos.getZ() >> 4, () -> {
                    add.run();
                    return null;
                });
            } else {
                this.world.moonrise$loadChunksAsync(this.pos, 16, Priority.HIGHER, chunks -> add.run());
            }
        }
    }

    private static final int SYNC_ATTEMPTS = 64;

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private RespawnEvents() {}

    /** 沒有床或重生錨時，要重生在哪個世界。 */
    public static ServerLevel world(final MinecraftServer server) {
        return server.overworld().lightcone$settings.vanillaRespawnSearch ? server.findRespawnDimension() : server.overworld();
    }

    public static boolean wanted() {
        // 原本的流程在尋找重生點期間會先把玩家移出世界，排隊的外掛與跨區域的指令這時就找不到他
        return PluginTiers.isActive() || TravelEvents.heard(PlayerRespawnEvent.getHandlerList()) || TravelEvents.heard(PlayerPostRespawnEvent.getHandlerList())
            || CanvasEvents.wantsRespawns();
    }

    public static void begin(final ServerPlayer player, final PlayerRespawnEvent.RespawnReason reason, final Consumer<ServerPlayer> complete) {
        final RespawnTurn turn = RespawnTurn.start(player.lightcone$respawning, null);
        if (turn == null) {
            return;
        }
        player.lightcone$travel = turn;
        locate(player, true, spot -> PortalTravel.back(player, turn, entity -> {
            final ServerPlayer current = (ServerPlayer)entity;
            current.lightcone$travel = null;
            // 找重生點的期間可能已經被外掛復活
            if (turn.continues(current.lightcone$respawning, current.isAlive())) {
                choose(current, turn, reason, spot, 0L, complete);
            } else {
                drop(current, turn, spot);
            }
        }, () -> drop(player, turn, spot)), () -> turn.end(player.lightcone$respawning));
    }

    /** 不重生了。 */
    private static void drop(final ServerPlayer player, final RespawnTurn turn, final Spot spot) {
        turn.end(player.lightcone$respawning);
        spot.release();
    }

    /**
     * 看完片尾，回到重生點。玩家這時不在任何世界裡，實體排程器不會執行，所以由處理他連線的區域繼續。
     * 找到重生點之前仍算在播放片尾，否則連線會當成他還在原本的世界裡處理。
     */
    public static void leaveCredits(final ServerPlayer player, final Consumer<ServerPlayer> complete) {
        final ServerLevel world = player.level();
        final ChunkPos pos = player.lightcone$creditsPos;
        final RespawnTurn turn = RespawnTurn.start(player.lightcone$respawning, pos);
        if (turn == null) {
            return;
        }
        locate(player, false, spot -> RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, pos.x(), pos.z(), () -> {
            ActionHold.beforeUnit(ActionHold.ANY);
            try {
                if (player.lightcone$creditsPos != pos || !turn.continues(player.lightcone$respawning, false)) {
                    return; // 等待期間斷線了
                }
                turn.decide();
                final Location to = fire(player, spot, PlayerRespawnEvent.RespawnReason.END_PORTAL);
                if (to != null && player.lightcone$creditsPos == pos) {
                    respawn(player, reachable(to), to.clone(), spot, PlayerRespawnEvent.RespawnReason.END_PORTAL, 0L, true, complete);
                }
            } finally {
                turn.end(player.lightcone$respawning);
            }
        }), () -> turn.end(player.lightcone$respawning));
    }

    /**
     * 排隊的外掛要求立刻重生。單一主執行緒的伺服器在呼叫結束時，玩家已經活著站在重生點，外掛通常緊接著傳送他。
     *
     * @return 是否處理完；{@code false} 時要改用不等待的流程
     */
    public static boolean now(final ServerPlayer player, final PlayerRespawnEvent.RespawnReason reason) {
        if (!PluginContext.inPluginCode()) {
            return false;
        }
        TickThread.ensureTickThread(player, "Cannot respawn player");
        if (player.lightcone$dying || player.lightcone$respawning.get() != null) {
            return false;
        }
        final Spot spot = locateNow(player);
        if (spot == null) {
            return false;
        }
        final RespawnTurn turn = RespawnTurn.start(player.lightcone$respawning, null);
        if (turn == null) {
            spot.release(); // 載入重生點時別的外掛已經開始重生
            return false;
        }
        boolean chosen = false;
        try {
            // 載入重生點時可能觸發其他外掛
            TickThread.ensureTickThread(player, "Cannot respawn player");
            if (!player.isAlive() && player.valid) {
                chosen = true; // 之後由它自己收尾，可能要到別的區域繼續
                choose(player, turn, reason, spot, Entity.TELEPORT_FLAG_SYNC, null);
            }
        } finally {
            if (!chosen) {
                drop(player, turn, spot);
            }
        }
        return true;
    }

    private static void choose(
        final ServerPlayer player, final RespawnTurn turn, final PlayerRespawnEvent.RespawnReason reason, final Spot spot,
        final long teleportFlags, final Consumer<ServerPlayer> complete
    ) {
        turn.decide();
        Location to = null;
        try {
            to = fire(player, spot, reason);
        } finally {
            if (to == null) {
                drop(player, turn, spot);
            }
        }
        if (to != null) {
            finish(player, turn, reason, spot, to, to.clone(), teleportFlags, complete);
        }
    }

    /** 事件已經觸發，一定要重生完。處理函式把玩家傳走時，由他所在的區域繼續。 */
    private static void finish(
        final ServerPlayer player, final RespawnTurn turn, final PlayerRespawnEvent.RespawnReason reason, final Spot spot, final Location chosen,
        final Location target, final long teleportFlags, final Consumer<ServerPlayer> complete
    ) {
        resume(player, turn, () -> drop(player, turn, spot), current -> {
            final Location to = reachable(chosen);
            boolean left = false;
            try {
                long flags = teleportFlags;
                if (flags != 0L) {
                    prepare(to);
                    TickThread.ensureTickThread(current, "Cannot respawn player");
                    if (!current.lightcone$canLeaveChunk() || !PluginTeleports.canEnter(((CraftWorld)to.getWorld()).getHandle(), CraftLocation.toVec3(to))) {
                        flags = 0L;
                    }
                }
                left = !respawn(current, to, target, spot, reason, flags, true, complete);
            } finally {
                // 丟例外時可能已經重生完，只是後面的步驟失敗，所以不看有沒有例外，也不看血量
                if (turn.used()) {
                    if (spot.charge() != null) {
                        spot.charge().keep();
                    }
                } else if (!left) {
                    drop(current, turn, spot);
                }
            }
            if (left) {
                finish(current, turn, reason, spot, to, target, 0L, complete);
            }
        });
    }

    /** 選好之後世界可能被卸載。事件不能再觸發一次，所以直接改到世界重生點。 */
    private static Location reachable(final Location to) {
        if (!((CraftWorld)to.getWorld()).getHandle().lightcone$state.isClosed()) {
            return to;
        }
        final ServerLevel world = MinecraftServer.getServer().findRespawnDimension();
        final LevelData.RespawnData data = world.getLevelData().getRespawnData();
        return CraftLocation.toBukkit(Vec3.atBottomCenterOf(data.pos()), world, data.yaw(), data.pitch());
    }

    /** @param paper 要不要觸發 Paper 重生完成的事件；不播片尾直接離開終界時，在 Paper 上只是傳送 */
    private static boolean respawn(
        final ServerPlayer player, final Location to, final Location target, final Spot spot, final PlayerRespawnEvent.RespawnReason reason,
        final long teleportFlags, final boolean paper, final Consumer<ServerPlayer> complete
    ) {
        final Location[] actual = {target};
        final CanvasEvents.Respawn canvas = !CanvasEvents.wantsRespawns() ? null : new CanvasEvents.Respawn(
            spot.bed(), spot.anchorSpawn() && reason != PlayerRespawnEvent.RespawnReason.END_PORTAL, spot.missingBlock(), reason);
        final UnaryOperator<Location> last = canvas == null ? null : planned -> {
            final Location chosen = canvas.choose(player, planned);
            if (chosen == planned) {
                return planned;
            }
            if (spot.charge() != null) {
                spot.charge().refund();
            }
            actual[0] = chosen;
            return reachable(chosen);
        };
        return player.lightcone$respawnAt(to, spot.missingBlock(), teleportFlags, last, placed -> {
            // 看完片尾不使用重生錨的電量，也沒有音效
            if (spot.anchorSpawn() && reason != PlayerRespawnEvent.RespawnReason.END_PORTAL) {
                player.connection.send(new ClientboundSoundPacket(SoundEvents.RESPAWN_ANCHOR_DEPLETE, SoundSource.BLOCKS,
                    player.getX(), player.getY(), player.getZ(), 1.0F, 1.0F, player.getRandom().nextLong()));
            }
            player.connection.restartClientLoadTimerAfterRespawn();
            if (paper) {
                CanvasEvents.call(new PlayerPostRespawnEvent(
                    player.getBukkitEntity(), actual[0], spot.bed(), spot.anchorSpawn(), spot.missingBlock(), reason), CanvasEvents.RESPAWN);
            }
            if (complete != null || canvas != null) {
                TravelEvents.complete(player, current -> {
                    if (complete != null) {
                        complete.accept((ServerPlayer)current);
                    }
                    if (canvas != null) {
                        canvas.finished((ServerPlayer)current, actual[0]);
                    }
                });
            }
        });
    }

    /**
     * 玩家已經離開世界，到重生點所在的區域觸發 Canvas 的事件，再放到它決定的位置。
     *
     * @param next 收到最後的位置與要使用的旗標
     */
    public static void ask(
        final ServerPlayer player, final Entity.EntityTreeNode tree, final ServerLevel origin, final Location to, final long teleportFlags,
        final UnaryOperator<Location> canvas, final BiConsumer<Location, Long> next
    ) {
        final ServerLevel world = ((CraftWorld)to.getWorld()).getHandle();
        final int chunkX = to.getBlockX() >> 4;
        final int chunkZ = to.getBlockZ() >> 4;
        final Runnable ask = () -> {
            final Location chosen = canvas.apply(to);
            // 改過的地方不一定已經載入，不能當場放下
            next.accept(chosen, chosen == to ? teleportFlags : teleportFlags & ~Entity.TELEPORT_FLAG_SYNC);
        };
        if ((teleportFlags & Entity.TELEPORT_FLAG_SYNC) != 0L
            || TickThread.isTickThreadFor(world, chunkX, chunkZ) && world.moonrise$areChunksLoaded(chunkX, chunkZ, chunkX, chunkZ)) {
            ask.run();
        } else {
            PortalTravel.visit(tree, origin, player.position(), world, new BlockPos(to.getBlockX(), to.getBlockY(), to.getBlockZ()), () -> {}, ask);
        }
    }

    /**
     * 不播片尾，直接從終界回到重生點。平常這是一次傳送，但 Canvas 的事件要在玩家離開世界之後觸發，所以當成片尾已經播完。
     * 只有監聽 Canvas 重生事件的外掛存在時使用。
     */
    static void leaveEnd(final ServerPlayer player, final Location to, final Spot spot) {
        final ServerLevel origin = player.level();
        final ServerLevel destination = ((CraftWorld)to.getWorld()).getHandle();
        if (!mayLeaveEnd(player, origin, destination)) {
            return;
        }
        player.setPortalCooldown();
        final Location target = TravelEvents.ask(player, to, PlayerTeleportEvent.TeleportCause.UNKNOWN, CanvasEvents.RESPAWN);
        if (target == null || !mayLeaveEnd(player, origin, ((CraftWorld)target.getWorld()).getHandle())) {
            return;
        }
        EndCredits.begin(player);
        origin.removePlayerImmediately(player, Entity.RemovalReason.CHANGED_DIMENSION);
        respawn(player, target, target.clone(), spot, PlayerRespawnEvent.RespawnReason.END_PORTAL, 0L, false, null);
    }

    private static boolean mayLeaveEnd(final ServerPlayer player, final ServerLevel origin, final ServerLevel destination) {
        return !destination.lightcone$state.isClosed() && player.level() == origin && player.canPortalAsync(destination, false)
            && origin.isAllowedToEnterPortal(destination) && (origin == destination || player.canTeleport(origin, destination));
    }

    /** 已經傳走的玩家還在途中時，等他抵達之後才執行。 */
    private static void resume(final ServerPlayer player, final RespawnTurn turn, final Runnable dropped, final Consumer<ServerPlayer> next) {
        if (TravelEvents.intact(player)) {
            next.accept(player);
        } else {
            resumeLater(player, turn, dropped, next, 5);
        }
    }

    /**
     * 新的工作單位不會延續先前的權杖，所以重新取得，移出世界到放進重生點之間才不會有別的外掛執行。
     *
     * @param moves 等待期間最多可以跟著玩家換幾次區域，超過就不先取得權杖，直接繼續
     */
    private static void resumeLater(
        final ServerPlayer player, final RespawnTurn turn, final Runnable dropped, final Consumer<ServerPlayer> next, final int moves
    ) {
        final boolean scheduled = player.getBukkitEntity().taskScheduler.schedule((final ServerPlayer current) -> {
            final boolean waited = moves > 0 && ActionHold.beforeUnit(ActionHold.ANY);
            if (!turn.continues(current.lightcone$respawning, current.isAlive())) {
                dropped.run(); // 這段期間已經由別的流程重生
            } else if (!TravelEvents.intact(current)) {
                if (!turn.retry()) {
                    LOGGER.warn("{} 的重生一直不能繼續，已放棄；玩家可以再要求重生。乘客：{}", current.getPlainTextName(), current.getPassengers());
                    dropped.run();
                    return;
                }
                resumeLater(current, turn, dropped, next, waited ? moves - 1 : moves); // 等待期間搬到別的區域，由那裡繼續
            } else {
                next.accept(current);
            }
        }, (final Entity retired) -> dropped.run(), 1L);
        if (!scheduled) {
            dropped.run();
        }
    }

    /** @return 重生的位置；玩家在事件裡斷線時是 {@code null} */
    static Location fire(final ServerPlayer player, final Spot spot, final PlayerRespawnEvent.RespawnReason reason) {
        final Location planned = spot.location().clone();
        final PlayerRespawnEvent event = new PlayerRespawnEvent(
            player.getBukkitEntity(), spot.location(), spot.bed(), spot.anchorSpawn(), spot.missingBlock(), reason);
        CanvasEvents.call(event, CanvasEvents.RESPAWN);
        if (player.connection.isDisconnected()) {
            spot.release();
            return null;
        }
        if (!planned.equals(event.getRespawnLocation())) {
            spot.release();
        }
        return event.getRespawnLocation();
    }

    /** 移出世界之後不可以再等待，所以先載入並取得目的地。 */
    private static void prepare(final Location to) {
        final ServerLevel world = ((CraftWorld)to.getWorld()).getHandle();
        final int chunkX = to.getBlockX() >> 4;
        final int chunkZ = to.getBlockZ() >> 4;
        RegionAccess.visit(world, chunkX, chunkZ, () -> loadAround(world, to.getBlockX(), to.getBlockZ(), 1));
        RegionAccess.claim(world, chunkX, chunkZ);
    }

    private static Void loadAround(final ServerLevel world, final int blockX, final int blockZ, final int radiusBlocks) {
        for (int z = blockZ - radiusBlocks >> 4; z <= blockZ + radiusBlocks >> 4; ++z) {
            for (int x = blockX - radiusBlocks >> 4; x <= blockX + radiusBlocks >> 4; ++x) {
                world.getChunk(x, z);
            }
        }
        return null;
    }

    // ───── 找重生點 ─────

    /** 不動到玩家。{@code next} 在重生點所在的區域執行。 */
    static void locate(final ServerPlayer player, final boolean useBlock, final Consumer<Spot> next) {
        locate(player, useBlock, next, () -> {});
    }

    /** @param failed 找重生點時丟出例外；{@code next} 不會執行 */
    private static void locate(final ServerPlayer player, final boolean useBlock, final Consumer<Spot> next, final Runnable failed) {
        final MinecraftServer server = player.level().getServer();
        final ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        final ServerLevel world = config == null ? null : server.getLevel(config.respawnData().dimension());
        if (world == null) {
            worldSpawn(server, false, next, failed);
            return;
        }
        final BooleanSupplier open = world.lightcone$state.unlessUnloaded(() -> worldSpawn(server, false, next, failed));
        // 站立點在方塊周圍，半徑一個區塊就不會再同步載入
        world.moonrise$loadChunksAsync(config.respawnData().pos(), 16, Priority.HIGHER, chunks -> {
            if (!open.getAsBoolean()) {
                return;
            }
            final Spot found;
            try {
                found = blockSpawn(world, config, useBlock);
            } catch (final Throwable thr) {
                failed.run();
                throw thr;
            }
            if (found == null) {
                worldSpawn(server, true, next, failed);
            } else {
                next.accept(found);
            }
        });
    }

    private static Spot locateNow(final ServerPlayer player) {
        final MinecraftServer server = player.level().getServer();
        final ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        final ServerLevel world = config == null ? null : server.getLevel(config.respawnData().dimension());
        if (world != null) {
            final BlockPos pos = config.respawnData().pos();
            final Spot found = RegionAccess.visit(world, pos.getX() >> 4, pos.getZ() >> 4, () -> {
                loadAround(world, pos.getX(), pos.getZ(), 16);
                return blockSpawn(world, config, true);
            });
            if (found != null) {
                return found;
            }
        }
        final ServerLevel spawnWorld = world(server);
        if (!spawnWorld.dimensionType().hasSkyLight() || spawnWorld.serverLevelData.getGameType() == GameType.ADVENTURE) {
            return null;
        }
        final RandomSource random = RandomSource.create();
        for (int i = 0; i < SYNC_ATTEMPTS; ++i) {
            final BlockPos rough = ServerPlayer.getRandomSpawn(spawnWorld, random);
            final BlockPos found = RegionAccess.visit(spawnWorld, rough.getX() >> 4, rough.getZ() >> 4, () -> {
                loadAround(spawnWorld, rough.getX(), rough.getZ(), 7);
                return ServerPlayer.findSpawnAround(spawnWorld, rough);
            });
            if (found != null) {
                final LevelData.RespawnData data = spawnWorld.getLevelData().getRespawnData();
                return new Spot(CraftLocation.toBukkit(Vec3.atBottomCenterOf(found), spawnWorld, data.yaw(), data.pitch()), false, false, world != null, null);
            }
        }
        return null;
    }

    private static Spot blockSpawn(final ServerLevel world, final ServerPlayer.RespawnConfig config, final boolean useBlock) {
        final ServerPlayer.RespawnPosAngle found = ServerPlayer.findRespawnAndUseSpawnBlock(world, config, useBlock).orElse(null);
        if (found == null) {
            return null;
        }
        Charge charge = null;
        if (found.consumeAnchorCharge() != null) {
            found.consumeAnchorCharge().run();
            charge = new Charge(world, config.respawnData().pos());
        }
        return new Spot(
            CraftLocation.toBukkit(found.position(), world, found.yaw(), found.pitch()), found.isBedSpawn(), found.isAnchorSpawn(), false, charge);
    }

    private static void worldSpawn(final MinecraftServer server, final boolean missingBlock, final Consumer<Spot> next, final Runnable failed) {
        final CallbackCompletable<Location> found = new CallbackCompletable<>();
        final ServerLevel world = world(server);
        final BooleanSupplier open = world.lightcone$state.unlessUnloaded(() -> worldSpawn(server, missingBlock, next, failed));
        found.addWaiter((location, failure) -> {
            if (!open.getAsBoolean()) {
                return;
            }
            if (location == null) {
                failed.run();
            } else {
                next.accept(new Spot(location, false, false, missingBlock, null));
            }
        });
        ServerPlayer.fudgeSpawnLocation(world, found);
    }
}
