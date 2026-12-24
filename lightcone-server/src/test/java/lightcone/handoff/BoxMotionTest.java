package lightcone.handoff;

import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoxMotionTest {

    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static void set(final BoxMotion motion, final String field, final Object value) throws Exception {
        final long offset = unsafe.objectFieldOffset(BoxMotion.class.getDeclaredField(field));
        if (value instanceof final Boolean flag) {
            unsafe.putBoolean(motion, offset, flag);
        } else {
            unsafe.putObject(motion, offset, value);
        }
    }

    /** 惱鬼只在自己的 tick 期間穿牆，出發時已經還原。沒有世界可以查，所以檢查了任何方塊都會失敗。 */
    @Test
    void 開始移動時穿得過牆就一路穿過去() throws Exception {
        final Vex vex = (Vex)unsafe.allocateInstance(Vex.class);
        assertTrue(!vex.noPhysics);
        final BoxMotion motion = (BoxMotion)unsafe.allocateInstance(BoxMotion.class);
        set(motion, "entity", vex);
        set(motion, "wanted", new Vec3(3.0, 0.0, 800.0));
        set(motion, "passesWalls", true);
        set(motion, "from", new Vec3(0.5, 64.0, 0.5));
        set(motion, "box", new AABB(0.3, 64.0, 0.3, 0.7, 64.8, 0.7));
        assertTrue(motion.advance(null));
        assertEquals(new Vec3(3.5, 64.0, 800.5), motion.destination());
    }
}
