package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.vibrations.VibrationInfo;
import net.minecraft.world.level.gameevent.vibrations.VibrationSelector;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PeriodTest {

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void 時間連續時和取餘數相同() {
        long previous = -1L;
        for (long now = 41L; now < 400L; ++now) {
            assertEquals(now % 30L == 0L, WorldTime.reached(previous, now, 30L), "時間 " + now);
            previous = now;
        }
    }

    /** 區域只有 10 TPS 時，每次看到的時間相差 2；餘數可能永遠不是 0。 */
    @Test
    void 時間跳過時每個週期仍觸發一次() {
        for (int stride = 1; stride <= 7; ++stride) {
            int count = 0;
            long previous = -1L;
            for (long now = 41L; now <= 641L; now += stride) {
                count += WorldTime.reached(previous, now, 30L) ? 1 : 0;
                previous = now;
            }
            assertEquals((previous - 41L + 11L) / 30L, count, "每次前進 " + stride);
        }
    }

    @Test
    void 時間停留時不重複觸發() {
        assertTrue(WorldTime.reached(59L, 60L, 30L));
        assertEquals(false, WorldTime.reached(60L, 60L, 30L));
    }

    /** 區域合併後時間可能變小，已經選到的振動仍要在下一個 tick 送出。 */
    @Test
    void 振動在加入後的下一個tick選出() {
        final VibrationInfo info = new VibrationInfo(GameEvent.STEP, 3.0F, Vec3.ZERO, null);
        final VibrationSelector selector = new VibrationSelector();
        selector.addCandidate(info, 100L);
        assertEquals(Optional.empty(), selector.chosenCandidate(100L));
        assertEquals(Optional.of(info), selector.chosenCandidate(101L));
        assertEquals(Optional.of(info), selector.chosenCandidate(40L));
    }
}
