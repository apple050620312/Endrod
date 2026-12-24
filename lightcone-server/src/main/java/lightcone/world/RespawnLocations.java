package lightcone.world;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelData;
import org.bukkit.Location;
import org.bukkit.craftbukkit.util.CraftLocation;
import org.jspecify.annotations.Nullable;

/** 不佔用呼叫者的區域，查玩家設定的重生點（Canvas 的外掛 API）。 */
public final class RespawnLocations {

    private RespawnLocations() {}

    /**
     * @param validate 載入那裡，確認床或重生錨還能用，回答實際站立的位置
     * @return 沒有設定、世界不存在，或驗證後不能用時是空的。要到別的區域驗證時，由那個區域完成
     */
    public static CompletableFuture<Optional<Location>> find(
        final MinecraftServer server, final ServerPlayer.@Nullable RespawnConfig config, final boolean validate
    ) {
        final LevelData.RespawnData data = config == null ? null : config.respawnData();
        final ServerLevel level = data == null ? null : server.getLevel(data.dimension());
        if (level == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if (!validate) {
            return CompletableFuture.completedFuture(Optional.of(CraftLocation.toBukkit(data.pos(), level, data.yaw(), data.pitch())));
        }
        final CompletableFuture<Optional<Location>> result = new CompletableFuture<>();
        final Runnable check = () -> {
            try {
                result.complete(ServerPlayer.findRespawnAndUseSpawnBlock(level, config, false)
                    .map(found -> CraftLocation.toBukkit(found.position(), level, found.yaw(), found.pitch())));
            } catch (final Throwable thrown) {
                result.completeExceptionally(thrown);
            }
        };
        final BlockPos pos = data.pos();
        final int minX = (pos.getX() - 16) >> 4;
        final int minZ = (pos.getZ() - 16) >> 4;
        final int maxX = (pos.getX() + 16) >> 4;
        final int maxZ = (pos.getZ() + 16) >> 4;
        if (TickThread.isTickThreadFor(level, minX, minZ, maxX, maxZ) && level.moonrise$areChunksLoaded(minX, minZ, maxX, maxZ)) {
            check.run();
            return result;
        }
        final BooleanSupplier open = level.lightcone$state.unlessUnloaded(() -> result.complete(Optional.empty()));
        level.moonrise$loadChunksAsync(pos, 16, Priority.NORMAL, chunks -> {
            if (open.getAsBoolean()) {
                check.run();
            }
        });
        return result;
    }
}
