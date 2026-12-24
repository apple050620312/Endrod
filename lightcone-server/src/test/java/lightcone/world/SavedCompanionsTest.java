package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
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

    private static final UUID BOAT = new UUID(0, 1);
    private static final UUID DONKEY = new UUID(0, 2);
    private static final UUID PIG = new UUID(0, 3);

    /** 還原到一半時外掛拿走的物品，不可以再寫回存檔。 */
    @Test
    void writesTheCurrentContentOfWithdrawnEntities() {
        final CompoundTag now = vehicle(DONKEY, "taken");
        now.put("Passengers", list(vehicle(new UUID(0, 9), "外掛的乘客留在世界裡")));
        final CompoundTag merged = SavedCompanions.merge(group(), Map.of(BOAT, Optional.of(vehicle(BOAT, "boat")), DONKEY, Optional.of(now)));
        final CompoundTag expected = group();
        expected.getCompoundOrEmpty("Entity").getListOrEmpty("Passengers").getCompoundOrEmpty(0).putString("items", "taken");
        assertEquals(expected, merged);
    }

    @Test
    void entitiesThatNeverJoinedKeepTheSavedContent() {
        assertEquals(group(), SavedCompanions.merge(group(), Map.of()));
    }

    /** 外掛移除的不會再出現；牠的乘客改坐在上一層，玩家也改騎存在的載具。 */
    @Test
    void removedEntitiesAreNotWritten() {
        final CompoundTag withoutDonkey = SavedCompanions.merge(group(), Map.of(DONKEY, Optional.empty()));
        assertEquals(1, withoutDonkey.getCompoundOrEmpty("Entity").getListOrEmpty("Passengers").size());
        assertEquals(BOAT, withoutDonkey.read("Attach", UUIDUtil.CODEC).orElseThrow());
        final CompoundTag withoutBoat = SavedCompanions.merge(group(), Map.of(BOAT, Optional.empty()));
        assertEquals(DONKEY, withoutBoat.getCompoundOrEmpty("Entity").read("UUID", UUIDUtil.CODEC).orElseThrow());
        assertEquals(DONKEY, withoutBoat.read("Attach", UUIDUtil.CODEC).orElseThrow());
        assertEquals(PIG, withoutBoat.getCompoundOrEmpty("Entity").getListOrEmpty("Passengers").getCompoundOrEmpty(0).read("UUID", UUIDUtil.CODEC).orElseThrow());
        assertNull(SavedCompanions.merge(group(), Map.of(BOAT, Optional.empty(), DONKEY, Optional.empty(), PIG, Optional.empty())));
    }

    /** 船上有驢子（玩家騎著）與豬。 */
    private static CompoundTag group() {
        final CompoundTag boat = vehicle(BOAT, "boat");
        boat.put("Passengers", list(vehicle(DONKEY, "donkey"), vehicle(PIG, "pig")));
        final CompoundTag ret = new CompoundTag();
        ret.store("Attach", UUIDUtil.CODEC, DONKEY);
        ret.put("Entity", boat);
        return ret;
    }

    private static CompoundTag vehicle(final UUID id, final String items) {
        final CompoundTag tag = new CompoundTag();
        tag.store("UUID", UUIDUtil.CODEC, id);
        tag.putString("items", items);
        return tag;
    }

    private static ListTag list(final CompoundTag... tags) {
        final ListTag list = new ListTag();
        list.addAll(java.util.List.of(tags));
        return list;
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
