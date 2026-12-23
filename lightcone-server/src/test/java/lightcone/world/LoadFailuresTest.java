package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

/** 合併時硬碟上的實體一定留著，同一個實體不會變成兩份。 */
class LoadFailuresTest {

    @Test
    void keepsWhatIsOnDiskAndAddsNewcomers() {
        final CompoundTag memory = chunk(entity(3), entity(4));
        LoadFailures.mergeEntities(chunk(entity(1), entity(2)), memory);
        assertEquals(List.of(1, 2, 3, 4), ids(memory));
    }

    @Test
    void entityAlreadyOnDiskIsNotDuplicated() {
        final CompoundTag onDisk = entity(1);
        onDisk.putInt("Marker", 7);
        final CompoundTag memory = chunk(entity(1), entity(2));
        LoadFailures.mergeEntities(chunk(onDisk), memory);
        assertEquals(List.of(1, 2), ids(memory));
        assertEquals(7, memory.getListOrEmpty("Entities").getCompoundOrEmpty(0).getIntOr("Marker", 0));
    }

    @Test
    void passengerOnDiskIsNotDuplicated() {
        final CompoundTag vehicle = entity(1);
        final CompoundTag middle = entity(2);
        middle.put("Passengers", list(entity(3)));
        vehicle.put("Passengers", list(middle));
        final CompoundTag memory = chunk(entity(3), entity(4));
        LoadFailures.mergeEntities(chunk(vehicle), memory);
        assertEquals(List.of(1, 4), ids(memory));
    }

    @Test
    void mergingAgainChangesNothing() {
        final CompoundTag first = chunk(entity(2));
        LoadFailures.mergeEntities(chunk(entity(1)), first);
        final CompoundTag second = chunk(entity(2));
        LoadFailures.mergeEntities(first, second);
        assertEquals(List.of(1, 2), ids(second));
    }

    @Test
    void nothingOnDiskKeepsMemory() {
        final CompoundTag memory = chunk(entity(5));
        LoadFailures.mergeEntities(null, memory);
        assertEquals(List.of(5), ids(memory));
    }

    private static CompoundTag entity(final int id) {
        final CompoundTag ret = new CompoundTag();
        ret.putIntArray("UUID", new int[] {0, 0, 0, id});
        return ret;
    }

    private static ListTag list(final CompoundTag... entities) {
        final ListTag ret = new ListTag();
        ret.addAll(List.of(entities));
        return ret;
    }

    private static CompoundTag chunk(final CompoundTag... entities) {
        final CompoundTag ret = new CompoundTag();
        ret.put("Entities", list(entities));
        return ret;
    }

    private static List<Integer> ids(final CompoundTag chunk) {
        final ListTag entities = chunk.getListOrEmpty("Entities");
        return IntStream.range(0, entities.size()).mapToObj(i -> entities.getCompoundOrEmpty(i).getIntArray("UUID").orElseThrow()[3]).toList();
    }
}
