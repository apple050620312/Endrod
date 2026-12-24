package lightcone.world;

import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndCreditsTest {

    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    /** 只有真的看完片尾才像死亡後一樣收回飛行等能力；沒播片尾就離開終界的玩家要保留。 */
    @Test
    void 只是借用離開世界的狀態不算在看片尾() throws Exception {
        final ServerPlayer player = (ServerPlayer)unsafe.allocateInstance(ServerPlayer.class);
        assertFalse(EndCredits.isWatching(player));
        player.lightcone$creditsPos = new ChunkPos(1, 2);
        assertFalse(EndCredits.isWatching(player), "沒有播片尾");
        player.wonGame = true;
        assertTrue(EndCredits.isWatching(player));
        player.lightcone$creditsPos = null;
        assertFalse(EndCredits.isWatching(player), "已經回到世界裡");
    }
}
