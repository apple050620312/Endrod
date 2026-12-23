package lightcone.world;

import java.util.Optional;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.players.NameAndId;

/** 玩家資料檔案存在，但是讀不出來。只能拒絕登入，不可以當成新玩家。 */
public final class UnreadablePlayerDataException extends RuntimeException {

    private final boolean temporary;

    /** @param temporary 檔案本身可能是好的，只是這次讀不到 */
    public UnreadablePlayerDataException(final NameAndId player, final boolean temporary, final Throwable cause) {
        super(player.name() + " (" + player.id() + ") 的玩家資料" + (temporary
            ? "這次讀不到，或是無法備份。已經拒絕登入，檔案保持原樣，重新登入會再讀一次。一直發生時，請檢查檔案權限、磁碟空間，以及有沒有其他程式鎖住檔案。"
            : "壞掉了，也沒有可以使用的上一次存檔。已經拒絕登入，檔案保持原樣。請從備份還原，或把檔案移走讓玩家重新開始。"), cause);
        this.temporary = temporary;
    }

    public boolean isTemporary() {
        return this.temporary;
    }

    /** 顯示給玩家看的原因。 */
    public DisconnectionDetails disconnection() {
        return new DisconnectionDetails(
            Component.literal(this.temporary
                ? "伺服器暫時讀不到你的玩家資料。為了避免原本的資料被蓋掉，現在不能登入，請稍後再試。一直不行時，請聯絡伺服器管理員。"
                : "伺服器讀不出你的玩家資料。為了避免原本的資料被蓋掉，現在不能登入，請聯絡伺服器管理員。"),
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(io.papermc.paper.connection.DisconnectionReason.UNKNOWN)
        );
    }
}
