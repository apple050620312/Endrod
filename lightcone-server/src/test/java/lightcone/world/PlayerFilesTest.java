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
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 有內容卻讀不出來時不可以當成新玩家，也不可以悄悄換成比較舊的那一份。 */
class PlayerFilesTest {

    private static final NameAndId PLAYER = new NameAndId(new UUID(1, 2), "Tester");
    private static final String NEW_PLAYER = "新玩家";

    @TempDir
    Path directory;

    private final String main = PLAYER.id() + ".dat";
    private final String old = PLAYER.id() + ".dat_old";
    private final String offline = UUIDUtil.createOfflinePlayerUUID(PLAYER.name()) + ".dat";

    @Test
    void noFileIsANewPlayer() {
        assertEquals(NEW_PLAYER, this.login(false));
        assertEquals(NEW_PLAYER, this.login(true));
    }

    @Test
    void readableFileIsUsedAndNothingChanges() throws IOException {
        this.put(this.main, "新");
        this.put(this.old, "舊");
        assertEquals("新", this.login(false));
        assertEquals(List.of(this.main, this.old), this.files());
    }

    @Test
    void emptyFileHasNothingToProtect() throws IOException {
        Files.createFile(this.directory.resolve(this.main));
        assertEquals(NEW_PLAYER, this.login(false));
        Files.createFile(this.directory.resolve(this.old));
        assertEquals(NEW_PLAYER, this.login(true));
        this.put(this.old, "舊");
        assertEquals("舊", this.login(false));
    }

    @Test
    void corruptFileIsBackedUpBeforeUsingTheOldOne() throws IOException {
        final byte[] corrupt = this.corrupt(this.main);
        this.put(this.old, "舊");
        assertEquals("舊", this.login(false));
        assertEquals("舊", this.login(false));
        final List<String> backups = this.files().stream().filter(name -> name.contains("_corrupted_")).toList();
        assertEquals(1, backups.size());
        assertArrayEquals(corrupt, Files.readAllBytes(this.directory.resolve(backups.getFirst())));
    }

    @Test
    void failedBackupRefusesLogin() throws IOException {
        this.corrupt(this.main);
        this.put(this.old, "舊");
        final Path obstacle = PlayerFiles.corruptBackup(this.directory.resolve(this.main));
        Files.createDirectory(obstacle);
        Files.createFile(obstacle.resolve("x"));
        this.refused(false);
    }

    @Test
    void bothCorruptRefusesLogin() throws IOException {
        this.corrupt(this.main);
        this.corrupt(this.old);
        assertFalse(this.refused(false).isTemporary());
        assertEquals(List.of(this.main, this.old), this.files());
    }

    @Test
    void onlyCorruptOldFileRefusesLogin() throws IOException {
        this.corrupt(this.old);
        assertFalse(this.refused(false).isTemporary());
        Files.createFile(this.directory.resolve(this.main));
        this.refused(false);
    }

    @Test
    void lockedFileNeverFallsBackToTheOldOne() throws IOException {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "只有 Windows 的鎖會擋住其他程式讀取");
        this.put(this.main, "新");
        this.put(this.old, "舊");
        try (FileChannel other = FileChannel.open(this.directory.resolve(this.main), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            other.lock();
            assertTrue(this.refused(false).isTemporary());
        }
        assertEquals("新", this.login(false));
        assertEquals(List.of(this.main, this.old), this.files());
    }

    @Test
    void unreadablePathNeverFallsBackToTheOldOne() throws IOException {
        // 資料夾打得開卻讀不到內容，和讀取錯誤一樣
        Files.createDirectory(this.directory.resolve(this.main));
        this.put(this.old, "舊");
        assertTrue(this.refused(false).isTemporary());
    }

    @Test
    void corruptOfflineFileDoesNotBlockANewPlayer() throws IOException {
        final byte[] corrupt = this.corrupt(this.offline);
        assertEquals(NEW_PLAYER, this.login(true));
        assertEquals(List.of(this.offline), this.files());
        assertArrayEquals(corrupt, Files.readAllBytes(this.directory.resolve(this.offline)));
    }

    @Test
    void offlineFileIsStillThereForTheSecondRead() throws IOException {
        this.put(this.offline, "離線");
        assertEquals("離線", this.login(true));
        assertEquals("離線", this.login(true));
        assertFalse(Files.exists(this.directory.resolve(this.offline)));
        assertTrue(Files.exists(this.directory.resolve(this.offline + ".offline-read")));
    }

    @Test
    void ownOldFileComesBeforeTheOfflineFile() throws IOException {
        this.put(this.old, "自己的");
        this.put(this.offline, "離線");
        assertEquals("自己的", this.login(true));
        assertEquals("自己的", this.login(true));
        assertEquals(List.of(this.old, this.offline).stream().sorted().toList(), this.files());
    }

    @Test
    void ownCorruptOldFileIsNotReplacedByTheOfflineFile() throws IOException {
        this.corrupt(this.old);
        this.put(this.offline, "離線");
        this.refused(true);
        assertEquals(2, this.files().size());
    }

    @Test
    void newerOfflineFileComesFirst() throws IOException {
        Files.createFile(this.directory.resolve(this.main));
        this.put(this.offline, "離線新");
        this.put(this.offline + "_old", "離線舊");
        assertEquals("離線新", this.login(true));
        assertEquals("離線新", this.login(true));
    }

    @Test
    void oldOfflineFileIsUsedWhenItIsTheOnlyOne() throws IOException {
        this.put(this.offline + "_old", "離線舊");
        assertEquals("離線舊", this.login(true));
        assertEquals("離線舊", this.login(true));
    }

    @Test
    void offlineFileIsIgnoredInOfflineMode() throws IOException {
        this.put(this.offline, "離線");
        assertEquals(NEW_PLAYER, this.login(false));
        assertEquals(List.of(this.offline), this.files());
    }

    private String login(final boolean online) {
        return PlayerFiles.load(this.directory, PLAYER, online).map(tag -> tag.getStringOr("mark", "?")).orElse(NEW_PLAYER);
    }

    private UnreadablePlayerDataException refused(final boolean online) {
        return assertThrows(UnreadablePlayerDataException.class, () -> this.login(online));
    }

    private void put(final String name, final String mark) throws IOException {
        final CompoundTag tag = new CompoundTag();
        tag.putString("mark", mark);
        NbtIo.writeCompressed(tag, this.directory.resolve(name));
    }

    private byte[] corrupt(final String name) throws IOException {
        this.put(name, "壞");
        final byte[] ret = Files.readAllBytes(this.directory.resolve(name));
        java.util.Arrays.fill(ret, 12, ret.length - 2, (byte)0xFF);
        Files.write(this.directory.resolve(name), ret);
        return ret;
    }

    private List<String> files() throws IOException {
        try (Stream<Path> files = Files.list(this.directory)) {
            return files.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }
}
