package lightcone.schedule;

import io.canvasmc.canvas.region.RegionThreadingTickManager;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.Objects;
import net.minecraft.network.protocol.game.ClientboundTickingStatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Chunk;
import org.bukkit.craftbukkit.CraftWorld;

/** Canvas 外掛 API 的 tick 速率與各區域的暫停、衝刺。速率由所有區域共用，和 {@code /tick rate} 相同。 */
public final class RegionTicking implements RegionThreadingTickManager {

    public static final RegionTicking INSTANCE = new RegionTicking();

    private static final float MIN_RATE = 0.01F;
    private static final float MAX_RATE = 10_000.0F;

    private RegionTicking() {}

    private static ServerTickRateManager server() {
        return MinecraftServer.getServer().tickRateManager();
    }

    /** 目前在全域 tick，而且外掛暫停了它。 */
    public static boolean isGlobalPaused() {
        return RegionizedServer.isGlobalTickThread() && RegionizedServer.getGlobalTickData().lightcone$pace().isPaused();
    }

    @Override
    public float getTickRate() {
        return server().tickrate();
    }

    @Override
    public void setTickRate(final float rate) {
        if (!(rate >= MIN_RATE && rate <= MAX_RATE)) {
            throw new IllegalStateException("Tick rate must be between " + MIN_RATE + " and " + MAX_RATE + ", but found " + rate);
        }
        server().setTickRate(rate);
    }

    @Override
    public RegionHandle getHandleAt(final Chunk chunk) {
        return Objects.requireNonNull(
            ((CraftWorld)chunk.getWorld()).getHandle().regioniser.getRegionAtUnsynchronised(chunk.getX(), chunk.getZ()), "Region not present at location"
        ).getData().getTickManager();
    }

    @Override
    public RegionHandle getGlobalRegionHandle() {
        return RegionizedServer.getGlobalTickData().lightcone$pace();
    }

    @Override
    public void sendUpdateToAllPlayers() {
        final ServerTickRateManager server = server();
        for (final ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            player.connection.send(new ClientboundTickingStatePacket(server.tickrate(), player.lightcone$seesPause || server.isFrozen()));
        }
    }
}
