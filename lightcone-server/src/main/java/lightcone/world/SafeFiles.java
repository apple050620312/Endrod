package lightcone.world;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import lightcone.config.LightConeConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import org.slf4j.Logger;

/** 保護讀不出來的檔案，以及寫到一半就中斷的檔案。 */
public final class SafeFiles {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneId.systemDefault());
    private static final int RENAME_ATTEMPTS = 5;
    private static final String REGION_SUFFIX = ".backup";

    public static final boolean PROTECT_SHARED = LightConeConfig.get().saving.protectSharedData();
    public static final boolean PROTECT_PLAYERS = LightConeConfig.get().saving.protectPlayerData();

    @FunctionalInterface
    public interface Content {
        void writeTo(Path target) throws IOException;
    }

    private SafeFiles() {}

    /**
     * 在旁邊留一份讀不出來的檔案，之後就可以蓋掉原檔。檔名用原檔的修改時間，同一個檔案重複讀取失敗只會留一份。
     *
     * @return 是否可以蓋掉原檔；備份失敗時是 {@code false}
     */
    public static boolean backupUnreadable(final Path file) {
        try {
            if (Files.notExists(file)) {
                return true;
            }
            final Path name = file.resolveSibling(file.getFileName() + "_unreadable_" + modified(file));
            final Path unfinished = temporary(file);
            if (Files.isRegularFile(unfinished) && Files.size(unfinished) != 0L) {
                // 直接寫入原檔到一半就中斷時，完整的內容在暫存檔裡，下次寫入會蓋掉它
                final Path kept = backup(unfinished, name.resolveSibling(name.getFileName() + "_unfinished"));
                LOGGER.error("{} 上次沒有寫完，當時要寫入的內容保留在 {}", file, kept.getFileName());
            }
            if (Files.size(file) == 0L) {
                return true;
            }
            final Path kept = backup(file, name);
            LOGGER.error("{} 無法完整讀取，之後會寫入新的內容。原檔已經備份成 {}", file, kept.getFileName());
            return true;
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("{} 無法完整讀取，備份也失敗。備份成功之前不會寫入這個檔案", file, ex);
            return false;
        }
    }

    /** 區域檔改寫標頭之前的備份位置。 */
    public static Path regionBackup(final Path file) throws IOException {
        return file.resolveSibling(file.getFileName() + "." + modified(file) + REGION_SUFFIX);
    }

    /**
     * 完整複製一份。同名而且內容相同的備份已經存在時直接沿用，內容不同時另取檔名。
     *
     * @return 實際的備份位置
     */
    public static Path backup(final Path file, final Path backup) throws IOException {
        if (Files.exists(backup) && Files.mismatch(file, backup) == -1L) {
            return backup;
        }
        Path target = backup;
        if (Files.exists(backup)) {
            // 副檔名留在最後，才找得到
            final String name = backup.getFileName().toString();
            final int end = name.endsWith(REGION_SUFFIX) ? name.length() - REGION_SUFFIX.length() : name.length();
            target = backup.resolveSibling(name.substring(0, end) + "_" + System.nanoTime() + name.substring(end));
        }
        final Path temporary = temporary(target);
        try {
            Files.copy(file, temporary, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            Files.move(temporary, target);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return target;
    }

    /** 只能在背景執行緒呼叫，換名失敗時會等待。其他規則和 {@link #write} 相同。 */
    public static void writeCompressed(final CompoundTag tag, final Path file) throws IOException {
        write(file, true, target -> NbtIo.writeCompressed(tag, target));
    }

    /**
     * 先寫到旁邊再換名，寫到一半中斷時原檔還在。同一個檔案不可以同時寫入。
     *
     * <p>Windows 上其他程式開著檔案時不能換名，這時改成直接寫入原檔。寫入原檔途中失敗，會留下暫存檔。
     *
     * @param mayWait 換名失敗時可不可以等一下再試；在區域執行緒上一定要是 {@code false}
     */
    public static void write(final Path file, final boolean mayWait, final Content content) throws IOException {
        // 換名會把符號連結換成一般檔案
        final Path target = Files.isSymbolicLink(file) ? file.toRealPath() : file;
        final Path temporary = temporary(target);
        try {
            content.writeTo(temporary);
        } catch (final Throwable ex) {
            delete(temporary);
            throw ex;
        }

        final IOException failure = rename(temporary, target, mayWait ? RENAME_ATTEMPTS : 1);
        if (failure == null) {
            return;
        }
        try {
            // 先讀完再開啟原檔，記憶體不足時原檔還沒有改變
            final byte[] bytes = Files.readAllBytes(temporary);
            // 不可以先截斷：檔案被鎖住時截斷會成功、寫入卻會失敗
            try (RandomAccessFile out = new RandomAccessFile(target.toFile(), "rw")) {
                out.write(bytes);
                out.setLength(bytes.length);
            }
        } catch (final IOException | OutOfMemoryError ex) {
            ex.addSuppressed(failure);
            LOGGER.error("無法寫入 {}，這次的內容保留在 {}", target, temporary.getFileName());
            throw ex;
        }
        LOGGER.warn("{} 正被其他程式使用，不能換名，已經改成直接寫入（{}）", target, failure.toString());
        delete(temporary);
    }

    /** 玩家的進度與統計。在區域執行緒上呼叫，不等待。 */
    public static void writePlayer(final Path file, final Content content) throws IOException {
        if (PROTECT_PLAYERS) {
            write(file, false, content);
        } else {
            content.writeTo(file);
        }
    }

    private static IOException rename(final Path from, final Path to, final int attempts) {
        IOException failure = null;
        for (int i = 0; i < attempts; i++) {
            if (i != 0) {
                try {
                    Thread.sleep(20L << i);
                } catch (final InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return null;
            } catch (final AtomicMoveNotSupportedException ex) {
                return ex;
            } catch (final IOException ex) {
                failure = ex;
            }
        }
        return failure;
    }

    private static Path temporary(final Path file) {
        return file.resolveSibling(file.getFileName() + ".tmp");
    }

    private static String modified(final Path file) throws IOException {
        final Instant time = Files.getLastModifiedTime(file).toInstant();
        return TIME.format(time);
    }

    private static void delete(final Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (final IOException ex) {
            LOGGER.warn("無法刪除暫存檔 {}", file, ex);
        }
    }
}
