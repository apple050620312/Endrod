package lightcone.plugin;

import java.util.Set;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.cookie.CookiePacketTypes;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.ping.PingPacketTypes;

/**
 * 哪些玩家封包要先取得外掛權杖才開始處理。
 *
 * <p>會動到物品、方塊、實體或選單的都要：在執行封包之前取得，這時什麼都還沒讀，處理途中不管觸發哪些事件都不會有
 * 別的外掛插進來。移動、揮手這些次數很多的不取得，它們不搬動物品，造成的傷害與方塊變化由各自的流程處理。
 *
 * <p>每一種遊戲階段的封包都必須出現在其中一個集合，由測試檢查。遊戲新增封包時，測試會失敗。
 */
public final class PlayerPackets {

    /** 執行之前先取得權杖。 */
    public static final Set<PacketType<?>> HELD = Set.of(
        // 選單與物品欄
        GamePacketTypes.SERVERBOUND_CONTAINER_CLICK,
        GamePacketTypes.SERVERBOUND_CONTAINER_BUTTON_CLICK,
        GamePacketTypes.SERVERBOUND_CONTAINER_CLOSE,
        GamePacketTypes.SERVERBOUND_CONTAINER_SLOT_STATE_CHANGED,
        GamePacketTypes.SERVERBOUND_BUNDLE_ITEM_SELECTED,
        GamePacketTypes.SERVERBOUND_PLACE_RECIPE,
        GamePacketTypes.SERVERBOUND_RENAME_ITEM,
        GamePacketTypes.SERVERBOUND_SELECT_TRADE,
        GamePacketTypes.SERVERBOUND_SET_BEACON,
        GamePacketTypes.SERVERBOUND_SET_CARRIED_ITEM,
        GamePacketTypes.SERVERBOUND_SET_CREATIVE_MODE_SLOT,
        GamePacketTypes.SERVERBOUND_PICK_ITEM_FROM_BLOCK,
        GamePacketTypes.SERVERBOUND_PICK_ITEM_FROM_ENTITY,
        // 對方塊與實體操作
        GamePacketTypes.SERVERBOUND_PLAYER_ACTION,
        GamePacketTypes.SERVERBOUND_USE_ITEM_ON,
        GamePacketTypes.SERVERBOUND_USE_ITEM,
        GamePacketTypes.SERVERBOUND_ATTACK,
        GamePacketTypes.SERVERBOUND_INTERACT,
        // 起床會改床的方塊，也可能打開載具的物品欄
        GamePacketTypes.SERVERBOUND_PLAYER_COMMAND,
        // 重生、傳送與切換模式
        GamePacketTypes.SERVERBOUND_CLIENT_COMMAND,
        GamePacketTypes.SERVERBOUND_SPECTATOR_ACTION,
        GamePacketTypes.SERVERBOUND_TELEPORT_TO_ENTITY,
        GamePacketTypes.SERVERBOUND_CHANGE_GAME_MODE,
        // 管理者編輯方塊
        GamePacketTypes.SERVERBOUND_SET_COMMAND_BLOCK,
        GamePacketTypes.SERVERBOUND_SET_COMMAND_MINECART,
        GamePacketTypes.SERVERBOUND_SET_JIGSAW_BLOCK,
        GamePacketTypes.SERVERBOUND_JIGSAW_GENERATE,
        GamePacketTypes.SERVERBOUND_SET_STRUCTURE_BLOCK,
        GamePacketTypes.SERVERBOUND_SET_TEST_BLOCK,
        GamePacketTypes.SERVERBOUND_TEST_INSTANCE_BLOCK_ACTION
    );

    /** 內容先交給文字過濾，之後在另一個工作單位才修改世界，由 {@code ServerPlayer.queuePacketTask} 取得。 */
    public static final Set<PacketType<?>> HELD_LATER = Set.of(
        GamePacketTypes.SERVERBOUND_EDIT_BOOK,
        GamePacketTypes.SERVERBOUND_SIGN_UPDATE
    );

    /** 不取得。 */
    public static final Set<PacketType<?>> NOT_HELD = Set.of(
        // 每個 tick 都有，或連續操作時次數很多
        GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS,
        GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT,
        GamePacketTypes.SERVERBOUND_MOVE_PLAYER_ROT,
        GamePacketTypes.SERVERBOUND_MOVE_PLAYER_STATUS_ONLY,
        GamePacketTypes.SERVERBOUND_MOVE_VEHICLE,
        GamePacketTypes.SERVERBOUND_PADDLE_BOAT,
        GamePacketTypes.SERVERBOUND_PLAYER_INPUT,
        GamePacketTypes.SERVERBOUND_PUNCH,
        GamePacketTypes.SERVERBOUND_CLIENT_TICK_END,
        GamePacketTypes.SERVERBOUND_CHUNK_BATCH_RECEIVED,
        // 只確認位置或玩家自己的狀態
        GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION,
        GamePacketTypes.SERVERBOUND_PLAYER_ABILITIES,
        GamePacketTypes.SERVERBOUND_PLAYER_LOADED,
        // 設定、查詢與介面
        CommonPacketTypes.SERVERBOUND_CLIENT_INFORMATION,
        GamePacketTypes.SERVERBOUND_RECIPE_BOOK_CHANGE_SETTINGS,
        GamePacketTypes.SERVERBOUND_RECIPE_BOOK_SEEN_RECIPE,
        GamePacketTypes.SERVERBOUND_SEEN_ADVANCEMENTS,
        GamePacketTypes.SERVERBOUND_BLOCK_ENTITY_TAG_QUERY,
        GamePacketTypes.SERVERBOUND_ENTITY_TAG_QUERY,
        GamePacketTypes.SERVERBOUND_DEBUG_SUBSCRIPTION_REQUEST,
        GamePacketTypes.SERVERBOUND_CHANGE_DIFFICULTY,
        GamePacketTypes.SERVERBOUND_LOCK_DIFFICULTY,
        GamePacketTypes.SERVERBOUND_SET_GAME_RULE,
        // 直接交給外掛，伺服器自己沒有要保留的狀態
        CommonPacketTypes.SERVERBOUND_CUSTOM_PAYLOAD,
        CommonPacketTypes.SERVERBOUND_CUSTOM_CLICK_ACTION,
        CommonPacketTypes.SERVERBOUND_RESOURCE_PACK,
        CookiePacketTypes.SERVERBOUND_COOKIE_RESPONSE,
        // 聊天與指令另外排程；指令由指令的入口取得獨占
        GamePacketTypes.SERVERBOUND_CHAT,
        GamePacketTypes.SERVERBOUND_CHAT_ACK,
        GamePacketTypes.SERVERBOUND_CHAT_SESSION_UPDATE,
        GamePacketTypes.SERVERBOUND_CHAT_COMMAND,
        GamePacketTypes.SERVERBOUND_CHAT_COMMAND_SIGNED,
        GamePacketTypes.SERVERBOUND_COMMAND_SUGGESTION,
        // 連線
        GamePacketTypes.SERVERBOUND_CONFIGURATION_ACKNOWLEDGED,
        CommonPacketTypes.SERVERBOUND_KEEP_ALIVE,
        CommonPacketTypes.SERVERBOUND_PONG,
        PingPacketTypes.SERVERBOUND_PING_REQUEST
    );

    private PlayerPackets() {}

    /**
     * 執行封包之前呼叫，需要時取得權杖。
     *
     * @return 等待過：玩家可能已經離線或搬到別的區域，要重新確認才可以執行
     */
    public static boolean hold(final Packet<?> packet) {
        return HELD.contains(packet.type()) && ActionHold.beforeUnit(ActionHold.ANY);
    }
}
