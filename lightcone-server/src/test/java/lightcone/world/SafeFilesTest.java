package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SafeFilesTest {

    @TempDir
    Path directory;

    @Test
    void sameContentIsBackedUpOnce() throws IOException {
        final Path file = this.directory.resolve("a.dat");
        Files.write(file, new byte[] {1, 2, 3});
        assertTrue(SafeFiles.backupUnreadable(file));
        assertTrue(SafeFiles.backupUnreadable(file));
        final List<Path> backups = this.others(file);
        assertEquals(1, backups.size());
        assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(backups.getFirst()));
    }

    @Test
    void differentContentWithTheSameTimeKeepsBoth() throws IOException {
        final Path file = this.directory.resolve("a.dat");
        Files.write(file, new byte[] {1});
        final var time = Files.getLastModifiedTime(file);
        assertTrue(SafeFiles.backupUnreadable(file));
        Files.write(file, new byte[] {2});
        Files.setLastModifiedTime(file, time);
        assertTrue(SafeFiles.backupUnreadable(file));
        assertEquals(2, this.others(file).size());
    }

    @Test
    void missingOrEmptyFileNeedsNoBackup() throws IOException {
        final Path file = this.directory.resolve("a.dat");
        assertTrue(SafeFiles.backupUnreadable(file));
        Files.createFile(file);
        assertTrue(SafeFiles.backupUnreadable(file));
        assertEquals(List.of(), this.others(file));
    }

    @Test
    void failedWriteKeepsTheOriginal() throws IOException {
        final Path file = this.directory.resolve("a.dat");
        SafeFiles.writeCompressed(tag(1), file);
        // 暫存檔的位置被資料夾佔用，寫入一定失敗
        final Path blocker = this.directory.resolve("a.dat.tmp");
        Files.createDirectory(blocker);
        Files.createFile(blocker.resolve("x"));
        assertThrows(IOException.class, () -> SafeFiles.writeCompressed(tag(2), file));
        assertEquals(tag(1), NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()));
    }

    @Test
    void writeReplacesAndLeavesNoTemporaryFile() throws IOException {
        final Path file = this.directory.resolve("a.dat");
        SafeFiles.writeCompressed(tag(1), file);
        SafeFiles.writeCompressed(tag(2), file);
        assertEquals(tag(2), NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()));
        assertEquals(List.of(), this.others(file));
        assertFalse(Files.exists(this.directory.resolve("a.dat.tmp")));
    }

    @Test
    void fileOpenedByAnotherProgramIsStillWritten() throws IOException {
        // Windows 上其他程式開著檔案時不能換名，但是可以寫入
        final Path file = this.directory.resolve("a.dat");
        SafeFiles.writeCompressed(tag(1), file);
        try (var other = new java.io.FileInputStream(file.toFile())) {
            SafeFiles.writeCompressed(tag(2), file);
        }
        assertEquals(tag(2), NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()));
        assertEquals(List.of(), this.others(file));
    }

    @Test
    void shorterContentLeavesNoOldTail() throws IOException {
        final Path file = this.directory.resolve("a.json");
        Files.writeString(file, "0123456789");
        try (var other = new java.io.FileInputStream(file.toFile())) {
            SafeFiles.write(file, false, target -> Files.writeString(target, "abc"));
        }
        assertEquals("abc", Files.readString(file));
    }

    @Test
    void lockedFileKeepsBothContents() throws IOException {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "只有 Windows 的鎖會擋住其他程式寫入");
        final Path file = this.directory.resolve("a.dat");
        SafeFiles.writeCompressed(tag(1), file);
        try (FileChannel other = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            other.lock();
            assertThrows(IOException.class, () -> SafeFiles.writeCompressed(tag(2), file));
        }
        assertEquals(tag(1), NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()));
        assertEquals(tag(2), NbtIo.readCompressed(this.directory.resolve("a.dat.tmp"), NbtAccounter.unlimitedHeap()));
    }

    @Test
    void failedEncodingKeepsTheOriginal() throws IOException {
        final Path file = this.directory.resolve("a.json");
        Files.writeString(file, "原本");
        assertThrows(OutOfMemoryError.class, () -> SafeFiles.write(file, false, target -> {
            Files.writeString(target, "寫到一半");
            throw new OutOfMemoryError("測試");
        }));
        assertEquals("原本", Files.readString(file));
        assertEquals(List.of(), this.others(file));
    }

    @Test
    void unfinishedReplacementIsKeptWithTheBackup() throws IOException {
        // 直接寫入原檔到一半就中斷時，完整的內容只在暫存檔裡，下次寫入不可以蓋掉它
        final Path file = this.directory.resolve("a.dat");
        Files.write(file, new byte[] {1});
        Files.write(this.directory.resolve("a.dat.tmp"), new byte[] {2, 3});
        assertTrue(SafeFiles.backupUnreadable(file));
        SafeFiles.writeCompressed(tag(9), file);
        boolean kept = false;
        for (final Path other : this.others(file)) {
            kept |= java.util.Arrays.equals(new byte[] {2, 3}, Files.readAllBytes(other));
        }
        assertTrue(kept);
        assertEquals(2, this.others(file).size());
    }

    private static CompoundTag tag(final int value) {
        final CompoundTag ret = new CompoundTag();
        ret.putInt("v", value);
        return ret;
    }

    private List<Path> others(final Path file) throws IOException {
        try (Stream<Path> files = Files.list(this.directory)) {
            return files.filter(path -> !path.equals(file)).toList();
        }
    }
}
