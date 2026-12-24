package lightcone.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 隨機加入、移除、移動與搬到另一個清單，陣列內容必須一直和逐一記錄的結果相同。 */
class SectionBoxesTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** 只需要欄位，不需要世界，所以不執行建構子。 */
    static Entity entity() throws ReflectiveOperationException {
        final var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Entity) ((Unsafe) field.get(null)).allocateInstance(Class.forName("net.minecraft.world.entity.item.ItemEntity"));
    }

    private static final class Section {
        final SectionBoxes boxes = new SectionBoxes();
        final List<Entity> model = new ArrayList<>();
        Entity[] storage = new Entity[4];

        void add(final Entity entity) {
            final int index = this.model.size();
            this.model.add(entity);
            if (index >= this.storage.length) {
                this.storage = Arrays.copyOf(this.storage, index * 2);
            }
            this.storage[index] = entity;
            this.boxes.add(index, entity, this.storage);
        }

        void remove(final Entity entity) {
            int index = 0;
            while (this.model.get(index) != entity) { // Entity#equals 需要編號
                ++index;
            }
            this.model.remove(index);
            final int size = this.model.size();
            System.arraycopy(this.storage, index + 1, this.storage, index, size - index);
            this.storage[size] = null;
            this.boxes.remove(index, entity, size);
        }
    }

    private static AABB box(final Random random) {
        final double x = random.nextInt(400);
        final double z = random.nextInt(400);
        return new AABB(x, 0, z, x + 1, 1, z + 1);
    }

    @Test
    void matchesModel() throws ReflectiveOperationException {
        for (int seed = 0; seed < 200; ++seed) {
            final Random random = new Random(seed);
            final Section[] sections = {new Section(), new Section()};
            for (int step = 0; step < 2000; ++step) {
                final Section section = sections[random.nextInt(2)];
                final Entity picked = section.model.isEmpty() ? null : section.model.get(random.nextInt(section.model.size()));
                switch (random.nextInt(8)) {
                    case 0, 1 -> {
                        final Entity entity = entity();
                        entity.setBoundingBox(box(random));
                        section.add(entity);
                    }
                    case 2 -> {
                        if (picked != null) {
                            section.remove(picked);
                        }
                    }
                    case 3 -> {
                        if (picked != null) { // 合併時先加入新的清單，才從舊的移除
                            final Section other = sections[section == sections[0] ? 1 : 0];
                            other.add(picked);
                            section.remove(picked);
                        }
                    }
                    default -> {
                        if (picked != null) {
                            picked.setBoundingBox(box(random));
                        }
                    }
                }
                final AABB query = box(random).inflate(random.nextInt(60));
                for (final Section checked : sections) {
                    for (int i = 0; i < checked.model.size(); ++i) {
                        assertEquals(checked.model.get(i).getBoundingBox().intersects(query), checked.boxes.mayIntersect(i, query));
                    }
                }
            }
        }
    }
}
