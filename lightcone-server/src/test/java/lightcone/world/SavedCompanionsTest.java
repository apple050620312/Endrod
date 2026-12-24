package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueOutput;
import org.junit.jupiter.api.Test;

/** 還沒放回世界的載具與珍珠，存檔時原樣寫回。 */
class SavedCompanionsTest {

    @Test
    void nothingSavedMeansNothingToKeep() {
        assertNull(SavedCompanions.of(new CompoundTag()));
    }

    @Test
    void writesBackEverythingBeforeRestoring() {
        final CompoundTag data = data();
        assertEquals(data, write(SavedCompanions.of(data)));
    }

    @Test
    void laterChangesToTheLoadedDataAreNotWritten() {
        final CompoundTag data = data();
        final SavedCompanions saved = SavedCompanions.of(data);
        data.getCompoundOrEmpty(SavedCompanions.VEHICLE_TAG).putInt("id", 9);
        assertEquals(data(), write(saved));
    }

    @Test
    void restoredPearlsAreWrittenByTheirOwner() {
        final SavedCompanions saved = SavedCompanions.of(data());
        saved.restoredPearls(1);
        assertEquals(1, saved.pearls().size());
        assertEquals(tag(3), saved.pearls().getFirst());
        saved.restoredPearls(2);
        assertTrue(saved.pearls().isEmpty());
        assertTrue(saved.hasVehicle());
    }

    @Test
    void restoredVehicleIsWrittenByThePlayer() {
        final SavedCompanions saved = SavedCompanions.of(data());
        saved.restoreVehicle(null, () -> assertTrue(saved.hasVehicle()));
        assertFalse(saved.hasVehicle());
        assertFalse(write(saved).contains(SavedCompanions.VEHICLE_TAG));
    }

    private static CompoundTag write(final SavedCompanions saved) {
        final TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
        saved.saveVehicle(output);
        new PlayerPearls().save(output, saved.pearls());
        return output.buildResult();
    }

    private static CompoundTag data() {
        final CompoundTag data = new CompoundTag();
        data.put(SavedCompanions.VEHICLE_TAG, tag(1));
        final ListTag pearls = new ListTag();
        pearls.add(tag(2));
        pearls.add(tag(3));
        data.put("ender_pearls", pearls);
        return data;
    }

    private static CompoundTag tag(final int id) {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("id", id);
        tag.putIntArray("UUID", new int[] {0, 0, 0, id});
        return tag;
    }
}
