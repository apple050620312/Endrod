package lightcone.world;

import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * 關閉伺服器、開始存檔之前整理玩家的騎乘關係。
 *
 * <p>有玩家騎著的實體不隨區塊存檔，由玩家存檔保存，而玩家存檔只在整組剛好有一位玩家時才寫入載具。Paper 關閉伺服器時玩家逐一離線，
 * 先離線的先下來，最後一位帶走載具；坐在玩家身上的實體則留在世界裡。這裡關閉伺服器時玩家不會離線，所以由這裡整理成相同的結果，
 * 每個實體剛好由其中一邊存檔。
 */
public final class ShutdownRiding {

    private ShutdownRiding() {}

    /**
     * 所有區域都已經停止、傳送中的實體都放回世界之後，任何區塊與玩家存檔之前呼叫。不觸發事件，也不移動任何實體。
     *
     * @param players 依離線的順序
     */
    public static void settle(final List<ServerPlayer> players) {
        for (final ServerPlayer player : players) {
            final boolean takesVehicle = takesVehicle(player);
            for (final Entity passenger : List.copyOf(player.getPassengers())) {
                passenger.unlinkVehicle(); // 玩家存檔不含坐在他身上的實體
            }
            if (!takesVehicle) {
                player.unlinkVehicle();
            }
        }
    }

    /** 玩家存檔會不會寫入他現在騎的整組。 */
    private static boolean takesVehicle(final ServerPlayer player) {
        final Entity root = player.getRootVehicle();
        return root.hasExactlyOnePlayerPassenger() && !(root instanceof ServerPlayer)
            && (player.lightcone$companions == null || !player.lightcone$companions.hasVehicle()); // 存檔會寫入還沒還原的載具
    }
}
