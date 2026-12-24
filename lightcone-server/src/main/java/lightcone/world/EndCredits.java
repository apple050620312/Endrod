package lightcone.world;

import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import lightcone.command.Functions;
import lightcone.plugin.RegionAccess;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketProcessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * 終界片尾。播放期間玩家已經離開世界，但連線仍由原本的區域處理。
 *
 * <p>玩家離開後不再載入區塊，這裡用票券留住區域，否則連線會跟著區域一起消失。
 */
public final class EndCredits {

    private static final TicketType<Long> TICKET = ChunkSystemTicketType.create("end_credits", Long::compareTo);

    private static final AtomicInteger WATCHING = new AtomicInteger(); // 正在看片尾的玩家數，沒有人時不必檢查連線

    private EndCredits() {}

    /** 玩家離開世界之前呼叫。 */
    public static void begin(final ServerPlayer player) {
        end(player);
        final ChunkPos pos = player.chunkPosition();
        player.level().moonrise$getChunkTaskScheduler().chunkHolderManager.addTicketAtLevel(
            TICKET, pos, ChunkHolderManager.MAX_TICKET_LEVEL, player.connection.disconnectTicketId
        );
        player.lightcone$creditsPos = pos;
        WATCHING.incrementAndGet();
    }

    /**
     * 畫面上真的在播片尾。不播片尾直接離開終界時，有外掛監聽 Canvas 的重生事件也會先離開世界，那時只是用 {@link #begin}
     * 留住區域。
     */
    public static boolean isWatching(final ServerPlayer player) {
        return player.lightcone$creditsPos != null && player.wonGame;
    }

    /** 連線已經交給別人，或玩家斷線時呼叫。沒有在播放片尾時不做任何事。 */
    public static void end(final ServerPlayer player) {
        final ChunkPos pos = player.lightcone$creditsPos;
        if (pos == null) {
            return;
        }
        player.lightcone$creditsPos = null;
        WATCHING.decrementAndGet();
        player.level().moonrise$getChunkTaskScheduler().chunkHolderManager.removeTicketAtLevel(
            TICKET, pos, ChunkHolderManager.MAX_TICKET_LEVEL, player.connection.disconnectTicketId
        );
    }

    /** 處理正在看片尾的玩家送來的封包。他們不在區域的玩家清單裡。 */
    public static void handlePackets(final RegionizedWorldData data) {
        if (WATCHING.get() == 0) {
            return;
        }
        for (final Connection connection : data.lightcone$connections()) {
            final ServerPlayer player = connection.getPlayer();
            if (player == null || player.lightcone$creditsPos == null) {
                continue;
            }
            final PacketProcessor packets = player.getBukkitEntity().packetProcessor;
            final BooleanSupplier owned = () -> player.lightcone$creditsPos != null && data.hasConnection(connection);
            while (owned.getAsBoolean() && packets.executeSinglePacket(owned)) {
                Functions.runDeferred();
                RegionAccess.safepoint(); // 離開片尾後，剩下的封包由新的區域處理
            }
        }
    }
}
