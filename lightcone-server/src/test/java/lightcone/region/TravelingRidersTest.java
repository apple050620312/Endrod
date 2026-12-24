package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ImmutableList;
import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 傳送途中的實體會出現在別的區域。讓牠坐上或被坐上，抵達時會因為兩者在不同區域而不能加入世界，連同物品一起消失。 */
class TravelingRidersTest {

    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static Entity create(final boolean traveling) throws Exception {
        final Entity entity = (Entity)unsafe.allocateInstance(ArmorStand.class);
        entity.passengers = ImmutableList.of();
        entity.lightcone$arrive = traveling ? () -> {} : null;
        return entity;
    }

    private static void assertRefused(final Entity passenger, final Entity vehicle) {
        assertFalse(passenger.startRiding(vehicle, true, true));
        assertNull(passenger.getVehicle());
        assertTrue(vehicle.getPassengers().isEmpty());
    }

    @Test
    void 不能坐上傳送途中的載具() throws Exception {
        assertRefused(create(false), create(true));
    }

    @Test
    void 傳送途中的實體不能坐上載具() throws Exception {
        assertRefused(create(true), create(false));
    }
}
