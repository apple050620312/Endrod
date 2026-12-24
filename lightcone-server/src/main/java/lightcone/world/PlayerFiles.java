package lightcone.world;

import com.mojang.logging.LogUtils;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.storage.FileNameDateFormatter;
import org.slf4j.Logger;

/**
 * 登入時讀取玩家資料。離線存檔會蓋掉原檔，所以只有確定沒有內容的時候才可以當成新玩家。
 *
 * <p>登入過程會讀兩次，第一次決定位置，第二次才套用，兩次的結果要一致。
 */
public final class PlayerFiles {

    private static final Logger LOGGER = LogUtils.getLogger();

    private enum State { MISSING, EMPTY, CORRUPT, READ }

    private record Result(State state, CompoundTag tag) {}

    private PlayerFiles() {}

    /**
     * @param online 線上模式；玩家自己的兩份檔案都沒有內容時，改用同名的離線 UUID 檔案
     * @return 空的代表新玩家
     */
    public static Optional<CompoundTag> load(final Path directory, final NameAndId player, final boolean online) throws UnreadablePlayerDataException {
        try {
            return loadFiles(directory, player, online);
        } catch (final IOException | OutOfMemoryError ex) {
            throw new UnreadablePlayerDataException(player, true, ex);
        }
    }

    private static Optional<CompoundTag> loadFiles(final Path directory, final NameAndId player, final boolean online) throws IOException {
        final Path mainFile = file(directory, player.id(), ".dat");
        final Path oldFile = file(directory, player.id(), ".dat_old");

        final Result main = read(mainFile);
        if (main.state == State.READ) {
            return Optional.of(main.tag);
        }
        final Result old = read(oldFile);
        if (old.state == State.READ) {
            if (main.state == State.CORRUPT) {
                // 之後存檔會把它換成 .dat_old，再下一次就刪掉了
                final Path backup = SafeFiles.backup(mainFile, corruptBackup(mainFile));
                LOGGER.error("{} 的玩家資料壞掉了，改用上一次的存檔。原檔已經備份成 {}", player.name(), backup.getFileName());
            }
            return Optional.of(old.tag);
        }
        if (main.state == State.CORRUPT || old.state == State.CORRUPT) {
            throw new UnreadablePlayerDataException(player, false, null);
        }
        // 自己的兩份都沒有內容，才可以借用離線檔案
        if (!online) {
            return Optional.empty();
        }
        final Optional<CompoundTag> offline = adoptOffline(directory, player, ".dat");
        return offline.isPresent() ? offline : adoptOffline(directory, player, ".dat_old");
    }

    /**
     * 離線 UUID 檔案只由名稱決定，可能是別人的，壞掉時不可以擋住這位玩家，也不可以更動。
     *
     * <p>先複製成玩家自己的檔案再改名，第二次讀取才讀得到。
     */
    private static Optional<CompoundTag> adoptOffline(final Path directory, final NameAndId player, final String suffix) throws IOException {
        final Path file = file(directory, UUIDUtil.createOfflinePlayerUUID(player.name()), suffix);
        final Result result = read(file);
        if (result.state != State.READ) {
            if (result.state == State.CORRUPT) {
                LOGGER.warn("同名的離線玩家檔案 {} 壞掉了，不使用也不更動", file);
            }
            return Optional.empty();
        }
        LOGGER.warn("{} 沒有自己的玩家資料，改用離線模式的檔案 {}", player.name(), file.getFileName());
        final Path own = file(directory, player.id(), ".dat");
        final Path temporary = own.resolveSibling(own.getFileName() + ".tmp");
        try {
            Files.copy(file, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.move(temporary, own, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
        try {
            Files.move(file, file.resolveSibling(file.getFileName() + ".offline-read"), StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException ex) {
            LOGGER.warn("無法把 {} 改名，內容已經複製給 {}", file, player.name(), ex);
        }
        return Optional.of(result.tag);
    }

    /** 讀不到內容時丟出例外；讀到了但是解不開，才算壞掉。 */
    private static Result read(final Path file) throws IOException {
        if (Files.notExists(file)) {
            return new Result(State.MISSING, null);
        }
        final byte[] bytes = Files.readAllBytes(file);
        if (bytes.length == 0) {
            return new Result(State.EMPTY, null);
        }
        try {
            return new Result(State.READ, NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.unlimitedHeap()));
        } catch (final Exception | StackOverflowError ex) {
            LOGGER.warn("玩家資料 {} 的內容壞掉了", file, ex);
            return new Result(State.CORRUPT, null);
        }
    }

    static Path corruptBackup(final Path file) throws IOException {
        final String name = file.getFileName().toString();
        final int dot = name.indexOf('.');
        final String time = Files.getLastModifiedTime(file).toInstant().atZone(ZoneId.systemDefault()).format(FileNameDateFormatter.FORMATTER);
        return file.resolveSibling(name.substring(0, dot) + "_corrupted_" + time + name.substring(dot));
    }

    private static Path file(final Path directory, final UUID id, final String suffix) {
        return directory.resolve(id + suffix);
    }
}
