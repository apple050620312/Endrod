package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.entity.raid.Raids;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 各場突襲在自己的區域編碼，較早開始的存檔可能比較晚的更晚完成。硬碟上要留下較新的那一份。 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class RaidSaveTest {

    @TempDir
    Path directory;
    private SavedDataStorage storage;
    private Raids raids;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void open() throws IOException {
        Files.createDirectories(this.directory.resolve("minecraft"));
        this.storage = new SavedDataStorage(this.directory, DataFixers.getDataFixer(), HolderLookup.Provider.create(Stream.empty()));
        this.raids = this.storage.computeIfAbsent(Raids.TYPE);
    }

    /** 各區域編碼完、合成一份之後寫入。用 {@code tick} 分辨是哪一份。 */
    private void write(final long save, final int tick) {
        final CompoundTag data = new CompoundTag();
        data.putInt("next_id", 1);
        data.putInt("tick", tick);
        this.storage.lightcone$write(Raids.TYPE, data, () -> this.raids.lightcone$endSave(save));
    }

    private int saved() throws IOException {
        this.storage.lightcone$awaitWrites();
        return NbtIo.readCompressed(this.directory.resolve("minecraft").resolve("raids.dat"), NbtAccounter.unlimitedHeap()).getCompoundOrEmpty("data").getIntOr("tick", -1);
    }

    @Test
    void 較早開始的存檔較晚完成時不會蓋掉新內容() throws IOException {
        final long first = this.raids.lightcone$beginSave();
        final long second = this.raids.lightcone$beginSave();
        this.write(second, 22);
        this.write(first, 11);
        assertEquals(22, this.saved());
        this.write(this.raids.lightcone$beginSave(), 33);
        assertEquals(33, this.saved());
    }

    @Test
    void 當場編碼之後先前送出的存檔就放棄() throws IOException {
        final long before = this.raids.lightcone$beginSave();
        this.raids.setDirty();
        this.storage.close(); // 世界已經停止，在目前的執行緒編碼
        this.write(before, 11);
        assertEquals(0, this.saved());
    }
}
