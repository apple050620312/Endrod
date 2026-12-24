package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 玩家每個 tick 發布的不可變狀態，給其他區域讀取，最多晚一個 tick。
 *
 * @param gone 已經死亡並從世界上消失，還沒重生；原版這時查不到這位玩家
 */
public record PlayerView(Level level, double x, double y, double z, double eyeY, boolean alive, boolean gone, boolean spectator, boolean affectsSpawning) {

    public static PlayerView of(final ServerPlayer player) {
        return new PlayerView(player.level(), player.getX(), player.getY(), player.getZ(), player.getEyeY(), player.isAlive(), player.broadcastedDeath,
            player.isSpectator(), EntitySelector.PLAYER_AFFECTS_SPAWNING.test(player));
    }

    /** 主人是在線上、但不屬於目前區域的玩家時回傳他的狀態，否則回傳 null。主人可能在別的世界。 */
    public static PlayerView remoteOwner(final EntityReference<?> owner, final Level level) {
        final ServerPlayer player = remotePlayer(owner, level);
        final PlayerView view = player == null ? null : player.lightcone$view;
        return view == null || view.gone ? null : view;
    }

    /** 回傳的玩家不屬於目前區域，只可以讀不會改變的資料，或放進他的收件匣。 */
    static ServerPlayer remotePlayer(final EntityReference<?> reference, final Level level) {
        if (reference == null || !(level instanceof final ServerLevel world) || !world.lightcone$settings.remoteCredit) {
            return null;
        }
        final ServerPlayer player = world.getServer().getPlayerList().getPlayer(reference.getUUID());
        return player == null || TickThread.isTickThreadFor(player) ? null : player;
    }

    /** 整個世界最近的玩家，包含目前區域的。沒有符合的玩家時回傳 null。 */
    public static PlayerView nearest(final ServerLevel level, final double x, final double y, final double z, final Predicate<PlayerView> filter) {
        PlayerView best = null;
        double bestDistance = Double.MAX_VALUE;
        for (final ServerPlayer player : level.players()) {
            final PlayerView view = player.lightcone$view;
            // 剛換世界的玩家，狀態可能還是舊世界的
            if (view == null || view.level != level || !filter.test(view)) {
                continue;
            }
            final double distance = view.distanceToSqr(x, y, z);
            if (distance < bestDistance) {
                best = view;
                bestDistance = distance;
            }
        }
        return best;
    }

    public double distanceToSqr(final double toX, final double toY, final double toZ) {
        final double dx = this.x - toX;
        final double dy = this.y - toY;
        final double dz = this.z - toZ;
        return dx * dx + dy * dy + dz * dz;
    }

    public Vec3 eyePosition() {
        return new Vec3(this.x, this.eyeY, this.z);
    }
}
