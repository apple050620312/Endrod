package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** 終界龍已經擊殺、出口與通道還沒產生的狀態要能存檔。 */
class DragonFightTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static CompoundTag write(final EnderDragonFight fight) {
        return (CompoundTag)EnderDragonFight.CODEC.encodeStart(NbtOps.INSTANCE, fight).getOrThrow();
    }

    @Test
    void 沒有等待中的收尾時存檔內容和原本相同() {
        assertFalse(write(EnderDragonFight.createDefault()).contains("lightcone_finishing"));
    }

    @Test
    void 等待中的收尾重新載入後還在() throws Exception {
        final Field field = EnderDragonFight.class.getDeclaredField("lightcone$finishing");
        field.setAccessible(true);
        final EnderDragonFight fight = EnderDragonFight.createDefault();
        field.setBoolean(fight, true);
        final EnderDragonFight loaded = EnderDragonFight.CODEC.parse(NbtOps.INSTANCE, write(fight)).getOrThrow();
        assertEquals(true, field.getBoolean(loaded));
    }
}
