package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** 用 {@code data} 把實體移到別的區域時，先載入座標以外的資料再傳送；傳送換成新的物件之後，UUID 就改不回來了。 */
class EntityDataMoveTest {

    @Test
    void 傳送之前載入的資料維持原本的座標與編號() {
        final UUID own = new UUID(1L, 2L);
        final CompoundTag tag = new CompoundTag();
        final ListTag pos = new ListTag();
        for (int i = 0; i < 3; ++i) {
            pos.add(DoubleTag.valueOf(5000.0));
        }
        tag.put(Entity.TAG_POS, pos);
        tag.store(Entity.TAG_UUID, UUIDUtil.CODEC, new UUID(3L, 4L));
        tag.putString("CustomName", "名稱");

        final CompoundTag here = WorldEdits.staying(tag, new Vec3(1.0, 2.0, 3.0), own);
        assertEquals(own, here.read(Entity.TAG_UUID, UUIDUtil.CODEC).orElseThrow());
        assertEquals(2.0, here.getListOrEmpty(Entity.TAG_POS).getDoubleOr(1, 0.0));
        assertEquals("名稱", here.getStringOr("CustomName", ""));
        assertEquals(new UUID(3L, 4L), tag.read(Entity.TAG_UUID, UUIDUtil.CODEC).orElseThrow(), "不可以改到傳進來的資料");
    }
}
