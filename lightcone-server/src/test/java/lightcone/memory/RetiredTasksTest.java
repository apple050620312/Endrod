package lightcone.memory;

import io.papermc.paper.threadedregions.EntityScheduler;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lightcone.config.LightConeConfig;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 實體消失之後，排在它身上的工作不會再執行。外掛留著實體物件時，這些工作也不該跟著留在記憶體。 */
class RetiredTasksTest {

    @TempDir
    Path dir;

    @AfterEach
    void restore() {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private static CraftEntity entity() throws ReflectiveOperationException {
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (CraftEntity)((Unsafe)field.get(null)).allocateInstance(CraftItem.class);
    }

    private static int waiting(final EntityScheduler scheduler) throws ReflectiveOperationException {
        final Field field = EntityScheduler.class.getDeclaredField("oneTimeDelayed");
        field.setAccessible(true);
        return ((Map<?, ?>)field.get(scheduler)).size();
    }

    private static List<String> retire(final EntityScheduler scheduler) {
        final List<String> told = new ArrayList<>();
        assertTrue(scheduler.schedule(entity -> told.add("執行"), entity -> told.add("甲"), 1L));
        assertTrue(scheduler.schedule(entity -> told.add("執行"), null, 5L));
        assertTrue(scheduler.schedule(entity -> told.add("執行"), entity -> {
            told.add("乙");
            assertFalse(scheduler.schedule(ignored -> told.add("執行"), null, 1L));
        }, 200L));
        scheduler.retire();
        told.sort(null);
        return told;
    }

    @Test
    void 通知之後就放掉() throws ReflectiveOperationException {
        final EntityScheduler scheduler = new EntityScheduler(entity());
        assertEquals(List.of("乙", "甲"), retire(scheduler));
        assertEquals(0, waiting(scheduler));
        assertFalse(scheduler.schedule(entity -> {}, null, 1L));
        assertEquals(0, waiting(scheduler));
    }

    @Test
    void 關閉時和Folia相同() throws Exception {
        LightConeConfig.load(Files.writeString(this.dir.resolve("lightcone.yml"), "memory:\n  release-retired-tasks: false\n"));
        final EntityScheduler scheduler = new EntityScheduler(entity());
        assertEquals(List.of("乙", "甲"), retire(scheduler));
        assertEquals(3, waiting(scheduler));
    }
}
