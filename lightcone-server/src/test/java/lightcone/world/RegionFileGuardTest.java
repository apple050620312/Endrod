package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionDataController.ReadData;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 改寫區域檔的標頭會讓讀不出來的區塊變成「沒有資料」，所以一定要先備份成功。每個檔案有 A、B、C 三個相鄰的區塊。 */
class RegionFileGuardTest {

    private static final String LOST = "沒有資料";

    // 重建標頭時用存檔時間判斷新舊
    private static long saves;

    @TempDir
    Path directory;

    private final int[] sector = new int[3];
    private ByteBuffer image;

    @BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "entities", "poi"})
    void headerIsRepairedAfterBackup(final String type) throws IOException {
        final byte[] broken = this.create(type, b -> b.putInt(0, 5000 << 8 | 3));
        try (RegionFileStorage storage = this.open(type)) {
            assertEquals("B", read(storage, 1));
            // 地形可以從內容找回位置，其他兩種找不回來
            assertEquals(type.equals("chunk") ? "A" : LOST, read(storage, 0));
        }
        final List<Path> backups = this.backups();
        assertEquals(1, backups.size());
        assertArrayEquals(broken, Files.readAllBytes(backups.getFirst()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "entities", "poi"})
    void failedBackupKeepsHeaderAndProtectsTheChunk(final String type) throws IOException {
        final byte[] broken = this.create(type, b -> b.putInt(0, 5000 << 8 | 3));
        final Path obstacle = this.blockBackup();
        try (RegionFileStorage storage = this.open(type)) {
            assertThrows(IOException.class, () -> read(storage, 0));
            assertThrows(IOException.class, () -> write(storage, 0, "新"));
            assertEquals("B", read(storage, 1));
            write(storage, 1, "B2");
            assertEquals("B2", read(storage, 1));
            assertEquals("C", read(storage, 2));
        }
        final byte[] after = Files.readAllBytes(this.file());
        assertEquals(ByteBuffer.wrap(broken).getInt(0), ByteBuffer.wrap(after).getInt(0));
        assertArrayEquals(this.sectors(broken, 0), this.sectors(after, 0));

        Files.delete(obstacle.resolve("x"));
        Files.delete(obstacle);
        try (RegionFileStorage storage = this.open(type)) {
            assertEquals(type.equals("chunk") ? "A" : LOST, read(storage, 0));
            assertEquals("B2", read(storage, 1));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"entities", "poi"})
    void overlappingChunkIsNotOverwrittenWithoutBackup(final String type) throws IOException {
        final byte[] broken = this.create(type, b -> b.putInt(0, b.getInt(0) + 1));
        this.blockBackup();
        try (RegionFileStorage storage = this.open(type)) {
            assertThrows(IOException.class, () -> read(storage, 1));
            for (int i = 0; i < 4; i++) {
                write(storage, 0, "A" + i);
                write(storage, 5 + i, "新");
            }
        }
        assertArrayEquals(this.sectors(broken, 1), this.sectors(Files.readAllBytes(this.file()), 1));
    }

    @Test
    void badLengthIsProtectedWhenBackupFails() throws IOException {
        final byte[] broken = this.create("chunk", b -> b.putInt(this.sector[0] * 4096, 900000));
        this.blockBackup();
        try (RegionFileStorage storage = this.open("chunk")) {
            assertThrows(IOException.class, () -> read(storage, 0));
            assertEquals("B", read(storage, 1));
        }
        assertArrayEquals(broken, Files.readAllBytes(this.file()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"entities", "poi"})
    void clearedLengthStillCountsAsContent(final String type) throws IOException {
        this.create(type, b -> b.putInt(this.sector[0] * 4096, 0));
        try (RegionFileStorage storage = this.open(type)) {
            assertThrows(IOException.class, () -> read(storage, 0));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"entities", "poi"})
    void zeroedSectorsHaveNothingToProtect(final String type) throws IOException {
        this.create(type, b -> Arrays.fill(b.array(), this.sector[0] * 4096, this.sector[1] * 4096, (byte)0));
        try (RegionFileStorage storage = this.open(type)) {
            assertEquals(LOST, read(storage, 0));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void temporaryFailureDuringRepairChangesNothing(final boolean outOfMemory) throws Exception {
        final byte[] broken = this.create("chunk", b -> b.putInt(this.sector[0] * 4096, 900000));
        try (RegionFileStorage storage = this.open("chunk")) {
            assertEquals("C", read(storage, 2));
            final Field field = RegionFile.class.getDeclaredField("file");
            field.setAccessible(true);
            final RegionFile region = storage.moonrise$getRegionFileIfLoaded(0, 0);
            final FileChannel real = (FileChannel)field.get(region);
            // 重建標頭會掃過整個檔案，讀到 C 的內容時失敗
            field.set(region, new FailingChannel(real, this.sector[2] * 4096L + 4L, outOfMemory));
            assertThrows(Throwable.class, () -> read(storage, 0));
            field.set(region, real);
            assertEquals("C", read(storage, 2));
        }
        assertArrayEquals(this.sectors(broken, 2), this.sectors(Files.readAllBytes(this.file()), 2));
        assertEquals(ByteBuffer.wrap(broken).getInt(0), ByteBuffer.wrap(Files.readAllBytes(this.file())).getInt(0));
    }

    /** 內容完好，只有長度欄位寫錯。太大的長度會蓋到後面的區塊，不可以因此丟掉它們。 */
    @ParameterizedTest
    @ValueSource(ints = {900000, 5 * 4096, 0, -5, 40})
    void wrongLengthIsRecoveredFromTheHeader(final int length) throws IOException {
        final byte[] broken = this.create("chunk", b -> b.putInt(this.sector[0] * 4096, length));
        // 長度太小時只會解不開，不會觸發重建，所以另外放一個錯誤的項目，讓開檔時就重建
        ByteBuffer.wrap(broken).putInt(9 * 4, 5000 << 8 | 3);
        Files.write(this.file(), broken);
        for (int i = 0; i < 2; i++) {
            try (RegionFileStorage storage = this.open("chunk")) {
                assertEquals("A", read(storage, 0));
                assertEquals("B", read(storage, 1));
                assertEquals("C", read(storage, 2));
            }
        }
        assertEquals(1, this.backups().size());
    }

    @Test
    void repeatedFailuresShareOneBackup() throws IOException {
        this.create("chunk", b -> b.putInt(0, 5000 << 8 | 3));
        final byte[] broken = Files.readAllBytes(this.file());
        for (int i = 0; i < 3; i++) {
            final var time = java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L);
            Files.write(this.file(), broken);
            Files.setLastModifiedTime(this.file(), time);
            try (RegionFileStorage storage = this.open("chunk")) {
                assertEquals("A", read(storage, 0));
            }
        }
        assertEquals(1, this.backups().size());
    }

    /** 重建一直失敗、其他區塊照常存檔時，檔案內容每次都不同，不可以每次都多一份備份。 */
    @Test
    void repeatedRepairFailuresDoNotPileUpBackups() throws IOException {
        // 只有掃描到的外部檔讀不到，C 的壓縮格式不認得
        this.create("chunk", b -> b.put(this.sector[2] * 4096 + 4, (byte)99));
        final byte[] broken = Files.readAllBytes(this.file());
        final Path external = this.directory.resolve("c.9.0.mcc");
        Files.write(external, compress(chunk("chunk", 9, "外部")));
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "只有 Windows 的鎖會擋住其他程式讀取");
        try (FileChannel other = FileChannel.open(external, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            other.lock();
            for (int i = 0; i < 4; i++) {
                try (RegionFileStorage storage = this.open("chunk")) {
                    assertThrows(IOException.class, () -> read(storage, 2));
                    write(storage, 0, "A" + i);
                    assertThrows(IOException.class, () -> read(storage, 2));
                }
            }
        }
        assertEquals(1, this.backups().size());
        assertArrayEquals(broken, Files.readAllBytes(this.backups().getFirst()));

        Files.delete(external);
        final byte[] latest = Files.readAllBytes(this.file());
        try (RegionFileStorage storage = this.open("chunk")) {
            assertEquals(LOST, read(storage, 2));
            assertEquals("A3", read(storage, 0));
        }
        // 真的要改寫標頭時，備份一定要有最新的內容
        boolean kept = false;
        for (final Path backup : this.backups()) {
            kept |= Arrays.equals(latest, Files.readAllBytes(backup));
        }
        assertEquals(true, kept);
        assertEquals(2, this.backups().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "entities", "poi"})
    void erasedHeaderIsRepairedOnceAfterBackup(final String type) throws IOException {
        final byte[] broken = this.create(type, b -> Arrays.fill(b.array(), 0, 8192, (byte)0));
        for (int i = 0; i < 3; i++) {
            try (RegionFileStorage storage = this.open(type)) {
                assertEquals(type.equals("chunk") ? "A" : LOST, read(storage, 0));
                assertEquals(type.equals("chunk") ? "C" : LOST, read(storage, 2));
            }
        }
        assertEquals(1, this.backups().size());
        assertArrayEquals(broken, Files.readAllBytes(this.backups().getFirst()));
    }

    @Test
    void erasedHeaderWithNothingLeftIsRepairedOnce() throws IOException {
        this.create("chunk", b -> Arrays.fill(b.array(), 0, this.sector[2] * 4096 + 500, (byte)0));
        for (int i = 0; i < 3; i++) {
            try (RegionFileStorage storage = this.open("chunk")) {
                assertEquals(LOST, read(storage, 2));
            }
        }
        assertEquals(1, this.backups().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"chunk", "entities", "poi"})
    void erasedHeaderIsProtectedWhenBackupFails(final String type) throws IOException {
        final byte[] broken = this.create(type, b -> Arrays.fill(b.array(), 0, 8192, (byte)0));
        this.blockBackup();
        try (RegionFileStorage storage = this.open(type)) {
            assertThrows(IOException.class, () -> read(storage, 1));
            assertThrows(IOException.class, () -> write(storage, 1, "新"));
        }
        assertArrayEquals(broken, Files.readAllBytes(this.file()));
    }

    /** 實體都離開之後，標頭沒有任何項目是正常的。 */
    @ParameterizedTest
    @ValueSource(strings = {"entities", "poi"})
    void clearedFileIsNormal(final String type) throws IOException {
        this.create(type, b -> { });
        try (RegionFileStorage storage = this.open(type)) {
            for (int x = 0; x < 3; x++) {
                storage.write(new net.minecraft.world.level.ChunkPos(x, 0), null);
            }
        }
        final byte[] cleared = Files.readAllBytes(this.file());
        try (RegionFileStorage storage = this.open(type)) {
            assertEquals(LOST, read(storage, 0));
        }
        assertArrayEquals(cleared, Files.readAllBytes(this.file()));
        assertEquals(List.of(), this.backups());
    }

    @Test
    void corruptExternalFileIsKeptWhenHeaderIsRepaired() throws IOException {
        this.create("chunk", b -> {
            b.putInt(this.sector[0] * 4096, 1);
            b.put(this.sector[0] * 4096 + 4, (byte)(2 | 128));
            b.putInt(this.sector[2] * 4096, 900000);
        });
        final byte[] external = {1, 2, 3, 4};
        Files.write(this.directory.resolve("c.0.0.mcc"), external);
        try (RegionFileStorage storage = this.open("chunk")) {
            assertEquals("C", read(storage, 2));
            assertEquals(LOST, read(storage, 0));
            write(storage, 0, "新");
        }
        try (Stream<Path> files = Files.list(this.directory)) {
            final List<Path> kept = files.filter(p -> p.getFileName().toString().startsWith("c.0.0.mcc")).toList();
            assertEquals(1, kept.size());
            assertArrayEquals(external, Files.readAllBytes(kept.getFirst()));
        }
    }

    @Test
    void lockedExternalFileDoesNotTriggerRepair() throws IOException {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "只有 Windows 的鎖會擋住其他程式讀取");
        final byte[] broken = this.create("chunk", b -> {
            b.putInt(this.sector[0] * 4096, 1);
            b.put(this.sector[0] * 4096 + 4, (byte)(2 | 128));
            b.putInt(this.sector[2] * 4096, 900000);
        });
        final Path external = this.directory.resolve("c.0.0.mcc");
        Files.write(external, compress(chunk("chunk", 0, "外部")));
        try (RegionFileStorage storage = this.open("chunk");
             FileChannel other = FileChannel.open(external, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            other.lock();
            assertThrows(IOException.class, () -> read(storage, 0));
            assertThrows(IOException.class, () -> read(storage, 2));
        }
        assertArrayEquals(broken, Files.readAllBytes(this.file()));
        try (RegionFileStorage storage = this.open("chunk")) {
            assertEquals("外部", read(storage, 0));
        }
    }

    private Path file() {
        return this.directory.resolve("r.0.0.mca");
    }

    private byte[] create(final String type, final Consumer<ByteBuffer> damage) throws IOException {
        this.image = ByteBuffer.allocate(4096 * 64);
        int next = 2;
        for (int x = 0; x < 3; x++) {
            final byte[] data = compress(chunk(type, x, "ABC".substring(x, x + 1)));
            final int count = (data.length + 5 + 4095) / 4096;
            this.sector[x] = next;
            this.image.putInt(x * 4, next << 8 | count);
            this.image.putInt(4096 + x * 4, 1);
            this.image.putInt(next * 4096, data.length + 1);
            this.image.put(next * 4096 + 4, (byte)2);
            this.image.put(next * 4096 + 5, data);
            next += count;
        }
        damage.accept(this.image);
        final byte[] ret = Arrays.copyOf(this.image.array(), next * 4096);
        Files.write(this.file(), ret);
        return ret;
    }

    private byte[] sectors(final byte[] file, final int x) {
        return Arrays.copyOfRange(file, this.sector[x] * 4096, x == 2 ? this.sector[2] * 4096 + 4096 : this.sector[x + 1] * 4096);
    }

    /** 備份的檔名由修改時間決定，先放一個同名的資料夾就會失敗。 */
    private Path blockBackup() throws IOException {
        final Path ret = SafeFiles.regionBackup(this.file());
        Files.createDirectory(ret);
        Files.createFile(ret.resolve("x"));
        return ret;
    }

    private List<Path> backups() throws IOException {
        try (Stream<Path> files = Files.list(this.directory)) {
            return files.filter(p -> p.toString().endsWith(".backup")).toList();
        }
    }

    private RegionFileStorage open(final String type) {
        return new RegionFileStorage(new RegionStorageInfo("test", Level.OVERWORLD, type), this.directory, false);
    }

    private static String read(final RegionFileStorage storage, final int x) throws IOException {
        for (int i = 0; i < 5; i++) {
            final ReadData data = storage.moonrise$readData(x, 0);
            if (data.result() == ReadData.ReadResult.NO_DATA) {
                return LOST;
            }
            final CompoundTag tag = data.result() == ReadData.ReadResult.SYNC_READ ? data.syncRead() : storage.moonrise$finishRead(x, 0, data);
            if (tag != null) {
                return tag.getStringOr("mark", "?");
            }
        }
        throw new AssertionError("一直重試");
    }

    private static void write(final RegionFileStorage storage, final int x, final String mark) throws IOException {
        storage.moonrise$finishWrite(x, 0, storage.moonrise$startWrite(x, 0, chunk("chunk", x, mark)));
    }

    private static CompoundTag chunk(final String type, final int x, final String mark) {
        final CompoundTag ret = new CompoundTag();
        ret.putInt("DataVersion", net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version());
        if (type.equals("chunk")) {
            ret.putInt("xPos", x);
            ret.putInt("zPos", 0);
            ret.putString("Status", "minecraft:full");
            ret.putLong("LastUpdate", ++saves);
        }
        ret.putString("mark", mark);
        ret.putLongArray("data", new Random(x).longs(700).toArray());
        return ret;
    }

    private static byte[] compress(final CompoundTag tag) throws IOException {
        final ByteArrayOutputStream ret = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(ret))) {
            NbtIo.write(tag, out);
        }
        return ret.toByteArray();
    }

    /** 讀到指定位置就失敗，其他照常。 */
    private static final class FailingChannel extends FileChannel {
        private final FileChannel real;
        private final long failAt;
        private final boolean outOfMemory;

        private FailingChannel(final FileChannel real, final long failAt, final boolean outOfMemory) {
            this.real = real;
            this.failAt = failAt;
            this.outOfMemory = outOfMemory;
        }

        @Override
        public int read(final ByteBuffer dst, final long position) throws IOException {
            if (position == this.failAt) {
                if (this.outOfMemory) {
                    throw new OutOfMemoryError("測試");
                }
                throw new IOException("測試");
            }
            return this.real.read(dst, position);
        }

        @Override public int read(final ByteBuffer dst) throws IOException { return this.real.read(dst); }
        @Override public long read(final ByteBuffer[] dsts, final int offset, final int length) throws IOException { return this.real.read(dsts, offset, length); }
        @Override public int write(final ByteBuffer src) throws IOException { return this.real.write(src); }
        @Override public long write(final ByteBuffer[] srcs, final int offset, final int length) throws IOException { return this.real.write(srcs, offset, length); }
        @Override public long position() throws IOException { return this.real.position(); }
        @Override public FileChannel position(final long position) throws IOException { this.real.position(position); return this; }
        @Override public long size() throws IOException { return this.real.size(); }
        @Override public FileChannel truncate(final long size) throws IOException { this.real.truncate(size); return this; }
        @Override public void force(final boolean metaData) throws IOException { this.real.force(metaData); }
        @Override public long transferTo(final long position, final long count, final WritableByteChannel target) throws IOException { return this.real.transferTo(position, count, target); }
        @Override public long transferFrom(final ReadableByteChannel src, final long position, final long count) throws IOException { return this.real.transferFrom(src, position, count); }
        @Override public int write(final ByteBuffer src, final long position) throws IOException { return this.real.write(src, position); }
        @Override public MappedByteBuffer map(final MapMode mode, final long position, final long size) throws IOException { return this.real.map(mode, position, size); }
        @Override public FileLock lock(final long position, final long size, final boolean shared) throws IOException { return this.real.lock(position, size, shared); }
        @Override public FileLock tryLock(final long position, final long size, final boolean shared) throws IOException { return this.real.tryLock(position, size, shared); }
        @Override protected void implCloseChannel() throws IOException { this.real.close(); }
    }
}
