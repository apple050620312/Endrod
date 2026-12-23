package lightcone.memory;

import net.minecraft.server.level.ServerPlayer;

/** 已經離線、物件卻還沒有被回收的玩家。 */
public final class OfflinePlayers {

    public static final RetentionWatch<ServerPlayer> WATCH = new RetentionWatch<>();

    private OfflinePlayers() {}
}
