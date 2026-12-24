package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionDataController.ReadData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 開著的檔案超過上限時，別的執行緒剛拿到、還沒使用的檔案可能被關閉，寫入、刪除與讀取都不可以失敗。 */
class RegionFileEvictionTest {

    private static final int LIMIT = 256; // 同時開啟的上限

    @TempDir
    Path directory;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @ParameterizedTest
    @ValueSource(strings = {"write", "delete", "read"})
    void fileClosedBeforeUseIsOpenedAgain(final String action) throws Exception {
        try (RegionFileStorage storage = new RegionFileStorage(new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), this.directory, false)) {
            write(storage, 0, 0, 1);
            final RegionFile file = storage.moonrise$getRegionFileIfLoaded(0, 0);
            final FutureTask<Integer> task = new FutureTask<>(() -> {
                switch (action) {
                    case "write" -> write(storage, 0, 0, 2);
                    case "delete" -> write(storage, 0, 0, null);
                    default -> { }
                }
                return read(storage, 0, 0);
            });
            synchronized (file) {
                startUntilBlocked(task); // 已經拿到檔案，還沒開始使用
                for (int other = 1; other <= LIMIT; other++) {
                    write(storage, other, 0, 0);
                }
                assertNull(storage.moonrise$getRegionFileIfLoaded(0, 0), "應該已經關閉");
            }
            final Integer expected = switch (action) {
                case "write" -> 2;
                case "delete" -> null;
                default -> 1;
            };
            assertEquals(expected, task.get(30, TimeUnit.SECONDS));
        }
    }

    /**
     * 太大的區塊另存成 .mcc 檔，讀取途中要再向存放區確認一次。這時別的執行緒可能拿著存放區的鎖，正在等著關閉同一個檔案，
     * 兩邊不可以互等。
     */
    @RepeatedTest(5)
    void readingAnOversizedChunkDoesNotWaitForEviction() throws Exception {
        final RegionFileStorage storage = new RegionFileStorage(new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), this.directory, false);
        final CompoundTag big = tag(0, 0, 1);
        final byte[] noise = new byte[2 << 20]; // 壓縮後仍超過 1 MB
        new Random(1).nextBytes(noise);
        big.putByteArray("noise", noise);
        storage.moonrise$finishWrite(0, 0, storage.moonrise$startWrite(0, 0, big));
        assertTrue(Files.exists(this.directory.resolve("c.0.0.mcc")));

        final FutureTask<ReadData> read = new FutureTask<>(() -> storage.moonrise$readData(0, 0));
        final FutureTask<Void> evict = new FutureTask<>(() -> {
            for (int other = 1; other <= LIMIT; other++) {
                write(storage, other, 0, 0);
            }
            return null;
        });
        synchronized (storage.moonrise$getRegionFileIfLoaded(0, 0)) {
            startUntilBlocked(read);
            startUntilBlocked(evict);
        }
        final ReadData data = read.get(30, TimeUnit.SECONDS);
        assertEquals(ReadData.ReadResult.SYNC_READ, data.result());
        assertEquals(1, data.syncRead().getIntOr("value", -1));
        evict.get(30, TimeUnit.SECONDS);
        storage.close(); // 互等時也會等在這裡，所以不放進 try
    }

    private static void startUntilBlocked(final FutureTask<?> task) {
        final Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        while (thread.getState() != Thread.State.BLOCKED) {
            assertTrue(thread.isAlive());
            Thread.onSpinWait();
        }
    }

    private static void write(final RegionFileStorage storage, final int file, final int z, final Integer value) throws IOException {
        storage.moonrise$finishWrite(file * 32, z, storage.moonrise$startWrite(file * 32, z, value == null ? null : tag(file, z, value)));
    }

    private static CompoundTag tag(final int file, final int z, final int value) {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("DataVersion", net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version());
        tag.putInt("xPos", file * 32);
        tag.putInt("zPos", z);
        tag.putInt("value", value);
        return tag;
    }

    private static Integer read(final RegionFileStorage storage, final int file, final int z) throws IOException {
        final ReadData data = storage.moonrise$readData(file * 32, z);
        return data.result() == ReadData.ReadResult.NO_DATA ? null : storage.moonrise$finishRead(file * 32, z, data).getIntOr("value", -1);
    }
}
