package lightcone.compat;

import java.util.Set;
import lightcone.config.LightConeConfig;
import lightcone.plugin.SharedInventories;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PositionMoveRotation;

/** 傳送時 CanvasMC 和 Folia 不同的做法。從它換過來時照做，其他伺服器不變。 */
public final class CanvasTravel {

    private CanvasTravel() {}

    /**
     * 不論傳到多近的地方，移動實體之前都先做：生物放棄正在走的路線；正在看 {@code root} 的物品欄或和牠交易的人關閉畫面。只處理 {@code root}，不包括乘客。
     *
     * @return {@code false} 代表處理函式把 {@code root} 移走了，這次傳送作廢
     */
    public static boolean prepare(final Entity root) {
        if (root instanceof final Mob mob && LightConeConfig.get().compat.likeCanvas()) {
            mob.getNavigation().stop();
        }
        return SharedInventories.closeViewers(root);
    }

    /**
     * 玩家離開原本的區域後呼叫，這時已經換成目的地的世界。先讓用戶端顯示載入畫面，不必等目的地的區塊載入完。
     *
     * <p>用戶端會因此關閉畫面，所以伺服器端還開著畫面時不送。目的地很近而且已經載入時也不送：CanvasMC 的區域比較大，在它那裡沒有離開。
     */
    public static void left(final ServerPlayer player) {
        if (needsLoading(player)) {
            showLoading(player, player.level());
        }
    }

    static boolean needsLoading(final ServerPlayer player) {
        return LightConeConfig.get().travel.loadingScreen() && !player.lightcone$nearby && player.connection != null && player.containerMenu == player.inventoryMenu;
    }

    /** 放回同一個世界之前呼叫。沒有找到傳送門而留在原地時，用戶端還以為在另一個世界。 */
    public static void returning(final ServerPlayer player, final ServerLevel world) {
        if (player.lightcone$loading != null && player.lightcone$loading != world) {
            showLoading(player, world);
        }
    }

    private static void showLoading(final ServerPlayer player, final ServerLevel world) {
        player.lightcone$loading = world;
        player.connection.send(new ClientboundRespawnPacket(player.createCommonSpawnInfo(world), ClientboundRespawnPacket.KEEP_ALL_DATA));
    }

    /** 放回同一個世界之後呼叫。用戶端顯示載入畫面時重建了玩家，要補送因此不見的內容；收到世界的資訊後載入畫面才會消失。 */
    public static void arrived(final ServerPlayer player) {
        if (player.lightcone$loading == null) {
            return;
        }
        player.lightcone$loading = null;
        final ServerLevel world = player.level();
        final PlayerList players = world.getServer().getPlayerList();
        player.onUpdateAbilities();
        player.connection.internalTeleport(PositionMoveRotation.of(player), Set.of()); // 重建後的玩家沒有方向與速度，要送完整的值
        players.sendPlayerPermissionLevel(player, false);
        players.sendLevelInfo(player, world);
        players.sendAllPlayerInfo(player);
        player.connection.send(new ClientboundSetExperiencePacket(player.experienceProgress, player.totalExperience, player.experienceLevel));
        players.sendActivePlayerEffects(player);
        player.getBukkitEntity().sendHealthUpdate();
    }
}
