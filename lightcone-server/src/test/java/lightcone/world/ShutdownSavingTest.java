package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionDataController.WriteData;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ShutdownSavingTest {

    private static final int FILES = 300; // 超過同時開啟的上限 256

    @TempDir
    Path directory;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void reset() {
        ShutdownSaving.reset();
    }

    @Test
    void filesAreTheSameAsWithoutIt() throws IOException {
        final Path normal = this.directory.resolve("normal");
        try (RegionFileStorage storage = open(normal)) {
            fill(storage);
        }

        final Path fast = this.directory.resolve("fast");
        ShutdownSaving.begin();
        assertTrue(ShutdownSaving.active());
        final RegionFileStorage storage = open(fast);
        fill(storage);
        assertFalse(ShutdownSaving.unsynced().isEmpty(), "超過上限的檔案要先關閉，之後才等硬碟");
        ShutdownSaving.close(List.of(storage));
        assertTrue(ShutdownSaving.unsynced().isEmpty());
        assertTrue(storage.lightcone$openFiles().stream().allMatch(RegionFile::lightcone$isClosed));

        assertEquals(contents(normal), contents(fast));
        assertEquals(FILES, contents(fast).size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void evictedFileCanBeWrittenAgain(final boolean fast) throws IOException {
        if (fast) ShutdownSaving.begin();
        final RegionFileStorage storage = open(this.directory);
        fill(storage);
        write(storage, new ChunkPos(1, 1), 7); // 第一個檔案已經被關閉過
        ShutdownSaving.close(List.of(storage));
        try (RegionFileStorage again = open(this.directory)) {
            assertEquals(7, again.read(new ChunkPos(1, 1)).getIntOr("value", -1));
            assertEquals(0, again.read(new ChunkPos(0, 0)).getIntOr("value", -1));
        }
    }

    @Test
    void writingAfterTheStorageIsClosedStillFails() throws IOException {
        final RegionFileStorage storage = open(this.directory);
        write(storage, new ChunkPos(0, 0), 1);
        storage.close();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(IOException.class, () -> write(storage, new ChunkPos(0, 0), 2)));
    }

    @Test
    void oneFailureDoesNotStopTheOthers() {
        final AtomicInteger done = new AtomicInteger();
        final List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            final int number = i;
            tasks.add(() -> {
                if (number % 10 == 0) {
                    throw new IOException("第 " + number + " 個");
                }
                done.incrementAndGet();
                return null;
            });
        }
        final IOException failure = assertThrows(IOException.class, () -> ShutdownSaving.runAll(tasks, 4));
        assertEquals(45, done.get());
        assertEquals(5, failure.getSuppressed().length);
    }

    @Test
    void interruptedThreadStillWaits() throws IOException {
        final AtomicInteger done = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        Thread.currentThread().interrupt();
        ShutdownSaving.runAll(List.of(() -> {
            started.countDown();
            Thread.sleep(200);
            done.incrementAndGet();
            return null;
        }), 1);
        assertTrue(Thread.interrupted(), "中斷狀態要留著");
        assertEquals(0, started.getCount());
        assertEquals(1, done.get());
    }

    @Test
    void waitingWritesAreBounded() {
        assertEquals(100, ShutdownSaving.pendingFor(1));
        assertEquals(256, ShutdownSaving.pendingFor(16));
        assertEquals(1000, ShutdownSaving.pendingFor(256));
        assertEquals(100, ShutdownSaving.pending(), "還沒開始關閉伺服器");
    }

    private static RegionFileStorage open(final Path folder) {
        return new RegionFileStorage(new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), folder, false);
    }

    private static void fill(final RegionFileStorage storage) throws IOException {
        for (int i = 0; i < FILES; i++) {
            write(storage, new ChunkPos(i * 32, 0), i);
        }
    }

    /** 和關閉伺服器時相同的兩個步驟：先壓縮，再寫入。 */
    private static void write(final RegionFileStorage storage, final ChunkPos pos, final int value) throws IOException {
        final CompoundTag tag = new CompoundTag();
        tag.putInt("DataVersion", net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version());
        tag.putInt("xPos", pos.x()); // 讀取時會核對位置
        tag.putInt("zPos", pos.z());
        tag.putInt("value", value);
        final WriteData data = storage.moonrise$startWrite(pos.x(), pos.z(), tag);
        storage.moonrise$finishWrite(pos.x(), pos.z(), data);
    }

    /** 每個檔案的內容，不含存檔時間。 */
    private static Map<String, Integer> contents(final Path folder) throws IOException {
        final Map<String, Integer> contents = new TreeMap<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (final Path file : (Iterable<Path>)files::iterator) {
                final byte[] bytes = Files.readAllBytes(file);
                Arrays.fill(bytes, 4096, 8192, (byte)0);
                contents.put(file.getFileName().toString(), Arrays.hashCode(bytes));
            }
        }
        return contents;
    }
}
