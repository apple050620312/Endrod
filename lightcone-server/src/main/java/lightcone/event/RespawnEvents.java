package lightcone.event;

import ca.spottedleaf.concurrentutil.completable.CallbackCompletable;
import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Location;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.bukkit.event.player.PlayerRespawnEvent;

/**
 * 有外掛監聽時的重生流程：先找重生點，回到玩家所在的區域觸發事件，最後才移出世界。
 * 原本的流程一開始就把玩家移出世界並補滿狀態，那時觸發事件會看到已經活著、又不在任何世界裡的玩家。
 */
public final class RespawnEvents {

    /** 正在找重生點。客戶端可以重複要求重生，只處理第一次。 */
    private static final class Pending {}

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

        Charge(final ServerLevel world, final BlockPos pos) {
            this.world = world;
            this.pos = pos;
        }

        void keep() {
            this.settled.set(true);
        }

        void giveBack() {
            if (!this.settled.compareAndSet(false, true)) {
                return;
            }
            this.world.moonrise$loadChunksAsync(this.pos, 16, Priority.HIGHER, chunks -> {
                // 這段期間重生錨可能被挖掉或換成別的方塊
                final BlockState state = this.world.getBlockState(this.pos);
                if (state.getBlock() instanceof RespawnAnchorBlock && state.getValue(RespawnAnchorBlock.CHARGE) < RespawnAnchorBlock.MAX_CHARGES) {
                    this.world.setBlockAndUpdate(this.pos, state.setValue(RespawnAnchorBlock.CHARGE, state.getValue(RespawnAnchorBlock.CHARGE) + 1));
                }
            });
        }
    }

    private RespawnEvents() {}

    public static boolean wanted() {
        return TravelEvents.heard(PlayerRespawnEvent.getHandlerList()) || TravelEvents.heard(PlayerPostRespawnEvent.getHandlerList());
    }

    public static void begin(final ServerPlayer player, final PlayerRespawnEvent.RespawnReason reason, final Consumer<ServerPlayer> complete) {
        if (player.lightcone$travel instanceof Pending) {
            return;
        }
        final Pending pending = new Pending();
        player.lightcone$travel = pending;
        locate(player, true, spot -> PortalTravel.back(player, pending, current -> {
            // 找重生點的期間可能已經被外掛復活
            if (current.isAlive()) {
                spot.release();
            } else {
                choose((ServerPlayer)current, reason, spot, complete);
            }
            if (current.lightcone$travel == pending) {
                current.lightcone$travel = null;
            }
        }, spot::release));
    }

    /**
     * 看完片尾，回到重生點。玩家這時不在任何世界裡，實體排程器不會執行，所以由處理他連線的區域繼續。
     * 找到重生點之前仍算在播放片尾，否則連線會當成他還在原本的世界裡處理。
     */
    public static void leaveCredits(final ServerPlayer player, final Consumer<ServerPlayer> complete) {
        if (player.lightcone$travel instanceof Pending) {
            return;
        }
        final Pending pending = new Pending();
        player.lightcone$travel = pending;
        final ServerLevel world = player.level();
        final ChunkPos pos = player.lightcone$creditsPos;
        locate(player, false, spot -> RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, pos.x(), pos.z(), () -> {
            if (player.lightcone$travel != pending || player.lightcone$creditsPos != pos) {
                return; // 等待期間斷線了
            }
            player.lightcone$travel = null;
            final Location to = fire(player, spot, PlayerRespawnEvent.RespawnReason.END_PORTAL);
            if (to != null && player.lightcone$creditsPos == pos) {
                respawn(player, to, to.clone(), spot, PlayerRespawnEvent.RespawnReason.END_PORTAL, complete);
            }
        }));
    }

    private static void choose(
        final ServerPlayer player, final PlayerRespawnEvent.RespawnReason reason, final Spot spot,
        final Consumer<ServerPlayer> complete
    ) {
        final Location to = fire(player, spot, reason);
        if (to == null) {
            return;
        }
        final Location target = to.clone();
        resume(player, spot::release, current -> {
            if (!respawn(current, to, target, spot, reason, complete)) {
                spot.release();
            } else if (spot.charge() != null) {
                spot.charge().keep();
            }
        });
    }

    private static boolean respawn(
        final ServerPlayer player, final Location to, final Location target, final Spot spot, final PlayerRespawnEvent.RespawnReason reason,
        final Consumer<ServerPlayer> complete
    ) {
        return player.lightcone$respawnAt(to, spot.missingBlock(), placed -> {
            // 看完片尾不使用重生錨的電量，也沒有音效
            if (spot.anchorSpawn() && reason != PlayerRespawnEvent.RespawnReason.END_PORTAL) {
                player.connection.send(new ClientboundSoundPacket(SoundEvents.RESPAWN_ANCHOR_DEPLETE, SoundSource.BLOCKS,
                    player.getX(), player.getY(), player.getZ(), 1.0F, 1.0F, player.getRandom().nextLong()));
            }
            player.connection.restartClientLoadTimerAfterRespawn();
            new PlayerPostRespawnEvent(player.getBukkitEntity(), target, spot.bed(), spot.anchorSpawn(), spot.missingBlock(), reason).callEvent();
            if (complete != null) {
                TravelEvents.complete(player, last -> complete.accept((ServerPlayer)last));
            }
        });
    }

    /** 死亡的玩家一定要重生完，所以不在目前的區域時不能放棄，改由擁有他的區域繼續。 */
    private static void resume(final ServerPlayer player, final Runnable dropped, final Consumer<ServerPlayer> next) {
        if (player.isRemoved()) {
            dropped.run();
        } else if (TravelEvents.intact(player)) {
            next.accept(player);
        } else if (!player.getBukkitEntity().taskScheduler.schedule(next, (final Entity retired) -> dropped.run(), 1L)) {
            dropped.run();
        }
    }

    /** @return 重生的位置；玩家在事件裡斷線時是 {@code null} */
    static Location fire(final ServerPlayer player, final Spot spot, final PlayerRespawnEvent.RespawnReason reason) {
        final Location planned = spot.location().clone();
        final PlayerRespawnEvent event = new PlayerRespawnEvent(
            player.getBukkitEntity(), spot.location(), spot.bed(), spot.anchorSpawn(), spot.missingBlock(), reason);
        event.callEvent();
        if (player.connection.isDisconnected()) {
            spot.release();
            return null;
        }
        if (!planned.equals(event.getRespawnLocation())) {
            spot.release();
        }
        return event.getRespawnLocation();
    }

    // ───── 找重生點 ─────

    /** 不動到玩家。{@code next} 在重生點所在的區域執行。 */
    static void locate(final ServerPlayer player, final boolean useBlock, final Consumer<Spot> next) {
        final MinecraftServer server = player.level().getServer();
        final ServerPlayer.RespawnConfig config = player.getRespawnConfig();
        final ServerLevel world = config == null ? null : server.getLevel(config.respawnData().dimension());
        if (world == null) {
            worldSpawn(server, false, next);
            return;
        }
        // 站立點在方塊周圍，半徑一個區塊就不會再同步載入
        world.moonrise$loadChunksAsync(config.respawnData().pos(), 16, Priority.HIGHER, chunks -> {
            final Spot found = blockSpawn(world, config, useBlock);
            if (found == null) {
                worldSpawn(server, true, next);
            } else {
                next.accept(found);
            }
        });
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

    private static void worldSpawn(final MinecraftServer server, final boolean missingBlock, final Consumer<Spot> next) {
        final CallbackCompletable<Location> found = new CallbackCompletable<>();
        found.addWaiter((location, failure) -> next.accept(new Spot(location, false, false, missingBlock, null)));
        ServerPlayer.fudgeSpawnLocation(server.findRespawnDimension(), found);
    }
}
