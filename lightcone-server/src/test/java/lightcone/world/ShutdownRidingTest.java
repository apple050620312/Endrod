package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.google.common.collect.ImmutableList;
import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 關閉伺服器前每個載具只能剩下一位玩家，坐在玩家身上的實體要留在世界裡。 */
class ShutdownRidingTest {

    private static Unsafe unsafe;
    private static Field vehicle;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
        vehicle = Entity.class.getDeclaredField("vehicle");
        vehicle.setAccessible(true);
    }

    private static <T extends Entity> T create(final Class<T> type) throws Exception {
        final T entity = type.cast(unsafe.allocateInstance(type));
        entity.passengers = ImmutableList.of();
        return entity;
    }

    private static void ride(final Entity passenger, final Entity on) throws Exception {
        vehicle.set(passenger, on);
        on.passengers = ImmutableList.<Entity>builder().addAll(on.passengers).add(passenger).build();
    }

    @Test
    void 多人共乘時由最後一位帶走() throws Exception {
        final Entity boat = create(ArmorStand.class);
        final ServerPlayer first = create(ServerPlayer.class);
        final ServerPlayer second = create(ServerPlayer.class);
        final ServerPlayer third = create(ServerPlayer.class);
        for (final ServerPlayer player : List.of(third, first, second)) {
            ride(player, boat);
        }
        ShutdownRiding.settle(List.of(first, second, third));
        assertEquals(List.of(third), boat.getPassengers());
        assertNull(first.getVehicle());
        assertSame(boat, third.getVehicle());
    }

    @Test
    void 疊起來的載具整組由最後一位帶走() throws Exception {
        final Entity cart = create(ArmorStand.class);
        final Entity camel = create(ArmorStand.class);
        final ServerPlayer first = create(ServerPlayer.class);
        final ServerPlayer second = create(ServerPlayer.class);
        ride(camel, cart);
        ride(first, camel);
        ride(second, camel);
        ShutdownRiding.settle(List.of(first, second));
        assertSame(cart, camel.getVehicle());
        assertEquals(List.of(second), camel.getPassengers());
    }

    @Test
    void 坐在玩家身上的留在世界裡() throws Exception {
        final ServerPlayer below = create(ServerPlayer.class);
        final Entity pig = create(ArmorStand.class);
        final ServerPlayer above = create(ServerPlayer.class);
        ride(pig, below);
        ride(above, pig);
        ShutdownRiding.settle(List.of(below, above));
        assertNull(pig.getVehicle());
        assertEquals(List.of(), below.getPassengers());
        assertSame(pig, above.getVehicle());
    }

    @Test
    void 還沒還原載具的玩家把現在騎的留在世界裡() throws Exception {
        final Entity boat = create(ArmorStand.class);
        final ServerPlayer normal = create(ServerPlayer.class);
        final ServerPlayer waiting = create(ServerPlayer.class);
        final CompoundTag data = new CompoundTag();
        data.put(SavedCompanions.VEHICLE_TAG, new CompoundTag());
        waiting.lightcone$companions = SavedCompanions.of(data);
        ride(normal, boat);
        ride(waiting, boat);
        ShutdownRiding.settle(List.of(normal, waiting));
        assertEquals(List.of(), boat.getPassengers());
    }

    @Test
    void 剛好一位玩家時不變() throws Exception {
        final Entity boat = create(ArmorStand.class);
        final Entity pig = create(ArmorStand.class);
        final ServerPlayer player = create(ServerPlayer.class);
        ride(player, boat);
        ride(pig, boat);
        ShutdownRiding.settle(List.of(player));
        assertEquals(List.of(player, pig), boat.getPassengers());
    }
}
