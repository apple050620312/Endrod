package lightcone.network;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.squid.GlowSquid;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.EyeOfEnder;
import net.minecraft.world.entity.projectile.ShulkerBullet;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

class VelocityFilterTest {

    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    /** 陣列依序是沒送位置、有送位置時的結果。 */
    @Test
    void keepsOnlyWhatClientsNeed() throws InstantiationException {
        final Map<Class<? extends Entity>, boolean[]> expected = Map.of(
            ItemEntity.class, new boolean[] {false, true},
            EyeOfEnder.class, new boolean[] {true, true},
            Squid.class, new boolean[] {true, true},
            GlowSquid.class, new boolean[] {true, true},
            ShulkerBullet.class, new boolean[] {true, true},
            EnderDragon.class, new boolean[] {true, true},
            Cow.class, new boolean[] {false, false},
            Arrow.class, new boolean[] {false, false},
            ThrownEnderpearl.class, new boolean[] {false, false},
            Minecart.class, new boolean[] {false, false}
        );
        for (final Map.Entry<Class<? extends Entity>, boolean[]> entry : expected.entrySet()) {
            final Entity entity = (Entity)unsafe.allocateInstance(entry.getKey());
            for (final boolean sent : new boolean[] {false, true}) {
                assertEquals(entry.getValue()[sent ? 1 : 0], VelocityFilter.needed(entity, sent), entry.getKey().getSimpleName() + " " + sent);
            }
        }
    }
}
