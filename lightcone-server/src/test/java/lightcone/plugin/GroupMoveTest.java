package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 整組拆開之後逐一移動，其中一個丟出例外。 */
class GroupMoveTest {

    private static final Vec3 HERE = new Vec3(1.0, 2.0, 3.0);
    private static final Vec3 THERE = new Vec3(4000.0, 2.0, 3.0);
    private static Unsafe unsafe;
    private static long position;

    private final Entity.EntityTreeNode rider = node();
    private final Entity.EntityTreeNode middle = node(this.rider);
    private final Entity.EntityTreeNode other = node();
    private final Entity.EntityTreeNode vehicle = node(this.middle, this.other);

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
        position = unsafe.objectFieldOffset(Entity.class.getDeclaredField("position"));
    }

    private static Entity.EntityTreeNode node(final Entity.EntityTreeNode... passengers) {
        try {
            final Entity entity = (Entity)unsafe.allocateInstance(ArmorStand.class);
            unsafe.putObject(entity, position, HERE);
            return new Entity.EntityTreeNode(null, entity, passengers.length == 0 ? null : passengers);
        } catch (final InstantiationException e) {
            throw new AssertionError(e);
        }
    }

    private Throwable move(final Entity failing, final boolean afterMoving, final RuntimeException thrown) {
        return DirectMoves.moveEach(this.vehicle, THERE, member -> {
            if (member == failing && !afterMoving) {
                throw thrown;
            }
            unsafe.putObject(member, position, THERE);
            if (member == failing) {
                throw thrown;
            }
        });
    }

    private List<Vec3> positions() {
        final List<Vec3> ret = new ArrayList<>();
        for (final Entity.EntityTreeNode node : List.of(this.vehicle, this.middle, this.rider, this.other)) {
            ret.add(node.root.position());
        }
        return ret;
    }

    @Test
    void 失敗的和牠的乘客留在原處而其他的照常移動() {
        final RuntimeException thrown = new IllegalStateException("測試");
        assertSame(thrown, this.move(this.middle.root, false, thrown));
        assertEquals(List.of(THERE, HERE, HERE, THERE), this.positions());
    }

    @Test
    void 載具失敗時整組留在原處() {
        final RuntimeException thrown = new IllegalStateException("測試");
        assertSame(thrown, this.move(this.vehicle.root, false, thrown));
        assertEquals(List.of(HERE, HERE, HERE, HERE), this.positions());
    }

    @Test
    void 已經到達才失敗時乘客要跟上() {
        final RuntimeException thrown = new IllegalStateException("測試");
        assertSame(thrown, this.move(this.middle.root, true, thrown));
        assertEquals(List.of(THERE, THERE, THERE, THERE), this.positions());
    }

    @Test
    void 沒有失敗時不丟出() {
        assertNull(this.move(null, false, null));
        DirectMoves.rethrow(null);
        final RuntimeException thrown = new IllegalStateException("測試");
        assertSame(thrown, assertThrows(IllegalStateException.class, () -> DirectMoves.rethrow(thrown)));
    }
}
