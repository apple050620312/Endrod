package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.world.entity.MobCategory;
import org.junit.jupiter.api.Test;

class SpawnCountsTest {

    private static SpawnCounts counts(final int chunks, final int monsters, final int creatures) {
        final Object2IntOpenHashMap<MobCategory> map = new Object2IntOpenHashMap<>();
        map.put(MobCategory.MONSTER, monsters);
        map.put(MobCategory.CREATURE, creatures);
        return SpawnCounts.of(chunks, map);
    }

    @Test
    void 加總包含區塊數與每一種生物() {
        final SpawnCounts sum = SpawnCounts.sum(counts(289, 40, 3), counts(100, 30, 0));
        assertEquals(389, sum.chunks());
        assertEquals(70, sum.count(MobCategory.MONSTER));
        assertEquals(3, sum.count(MobCategory.CREATURE));
        assertEquals(0, sum.count(MobCategory.AMBIENT));
    }

    @Test
    void 還沒計算過的區域不影響加總() {
        final SpawnCounts one = counts(1, 2, 3);
        assertSame(one, SpawnCounts.sum(null, one));
        assertSame(one, SpawnCounts.sum(one, null));
        assertNull(SpawnCounts.sum(null, null));
        assertEquals(0, SpawnCounts.EMPTY.chunks());
    }

    @Test
    void 加總不改變原本的快照() {
        final SpawnCounts a = counts(1, 1, 1);
        SpawnCounts.sum(a, counts(5, 5, 5));
        assertEquals(1, a.count(MobCategory.MONSTER));
    }
}
