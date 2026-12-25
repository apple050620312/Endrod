package lightcone.world;

import java.util.Optional;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 交點必須和原本的 clip 相同，沒打到時也不能當成打到。 */
class TravelClipsTest {

    @Test
    void hitsMatchClip() {
        final Vec3[] starts = {
            new Vec3(0.5, 0.5, -1.0),
            new Vec3(-2.0, 0.2, 0.5),
            new Vec3(0.5, 2.0, 0.5),
            new Vec3(0.5, 0.5, 0.5),
            new Vec3(3.0, 3.0, 3.0)
        };
        final Vec3[] ends = {
            new Vec3(0.5, 0.5, 2.0),
            new Vec3(2.0, 0.2, 0.5),
            new Vec3(0.5, -1.0, 0.5),
            new Vec3(0.5, 0.5, 0.5),
            new Vec3(4.0, 4.0, 4.0),
            new Vec3(0.5, 0.5, 0.5 + 1.0E-8)
        };
        for (final Vec3 from : starts) {
            for (final Vec3 to : ends) {
                final Optional<Vec3> expected = AABB.clip(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, from, to);
                final Vec3 actual = TravelClips.hit(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, from, to);
                if (expected.isEmpty()) {
                    assertNull(actual, from + " -> " + to);
                } else {
                    assertEquals(expected.get(), actual, from + " -> " + to);
                }
            }
        }
    }

    @Test
    void missStaysAMiss() {
        assertTrue(AABB.clip(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, new Vec3(2.0, 2.0, 2.0), new Vec3(3.0, 3.0, 3.0)).isEmpty());
        assertNull(TravelClips.hit(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, new Vec3(2.0, 2.0, 2.0), new Vec3(3.0, 3.0, 3.0)));
    }
}
