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
        Entity.TELEPORT_FLAG_NO_EVENT, Entity.TELEPORT_FLAG_DISMOUNT, Entity.TELEPORT_FLAG_END_PLATFORM,
        Entity.TELEPORT_FLAG_NO_PAPER_EVENT, Entity.TELEPORT_FLAG_NO_CANVAS_EVENT, Entity.TELEPORT_FLAG_PORTAL, Entity.TELEPORT_FLAG_STRICT, ServerPlayer.TELEPORT_FLAGS_PLAYER_RESPAWN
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

    /** 座標與朝向在傳送之前就算好了；一起帶著的話，送給客戶端時會再加一次。 */
    @Test
    void 相對的座標與朝向不算速度() {
        for (final Relative relative : Relative.values()) {
            assertEquals(Relative.DELTA.contains(relative), TravelEvents.keepVelocity(Set.of(relative)) != 0L, relative.name());
        }
        assertEquals(TravelEvents.keepVelocity(Relative.DELTA), TravelEvents.keepVelocity(Relative.ALL));
    }

    @Test
    void 每種速度各有自己的位元() {
        long used = 0L;
        for (final Relative relative : Relative.DELTA) {
            final long bit = TravelEvents.keepVelocity(Set.of(relative));
            assertNotEquals(0L, bit);
            assertEquals(0L, used & bit);
            used |= bit;
        }
        assertEquals(TravelEvents.keepVelocity(Relative.ALL), used);
        assertEquals(0L, TravelEvents.keepVelocity(Set.of()));
    }
}
