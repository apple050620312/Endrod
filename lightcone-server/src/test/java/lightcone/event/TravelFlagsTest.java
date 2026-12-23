package lightcone.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import org.junit.jupiter.api.Test;

class TravelFlagsTest {

    private static final long[] FLAGS = {
        Entity.TELEPORT_FLAG_LOAD_CHUNK, Entity.TELEPORT_FLAG_TELEPORT_PASSENGERS, Entity.TELEPORT_FLAG_UNMOUNT,
        Entity.TELEPORT_FLAG_NO_EVENT, Entity.TELEPORT_FLAG_DISMOUNT, Entity.TELEPORT_FLAG_END_PLATFORM, ServerPlayer.TELEPORT_FLAGS_PLAYER_RESPAWN
    };

    @Test
    void 旗標之間不重疊() {
        long used = TravelEvents.keepVelocity(Relative.ALL);
        for (final long flag : FLAGS) {
            assertEquals(1, Long.bitCount(flag));
            assertEquals(0L, used & flag);
            used |= flag;
        }
    }

    @Test
    void 每個方向各有自己的位元() {
        long used = 0L;
        for (final Relative relative : Relative.values()) {
            final long bit = TravelEvents.keepVelocity(Set.of(relative));
            assertNotEquals(0L, bit);
            assertEquals(0L, used & bit);
            used |= bit;
        }
        assertEquals(TravelEvents.keepVelocity(Relative.ALL), used);
        assertEquals(0L, TravelEvents.keepVelocity(Set.of()));
    }
}
