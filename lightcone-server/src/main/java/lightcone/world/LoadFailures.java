package lightcone.world;

import ca.spottedleaf.moonrise.common.util.WorldUtil;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import com.mojang.logging.LogUtils;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.slf4j.Logger;

/**
 * 載入失敗的區塊、實體與興趣點。記憶體裡的內容只是頂替，寫回去會蓋掉硬碟上原本的資料。
 *
 * <p>「來自載入失敗」記在資料物件上，跟著物件一起卸載。不可以記在 {@link NewChunkHolder}，它會重複使用，
 * 下次成功載入的資料會被誤認。這個類別只負責訊息、計數與合併。
 */
public final class LoadFailures {

    private static final Logger LOGGER = LogUtils.getLogger();
    // 整個磁碟都讀不到時不可以一直累積；超過之後不再逐一提示
    private static final int MAX_REPORTED = 65536;
    private static final int LISTED = 20;

    public enum Kind {
        CHUNK("地形", "region", "這段期間的變更不會儲存"),
        ENTITIES("實體", "entities", "這段期間進來的實體會在卸載時加回去"),
        POI("興趣點", "poi", "這段期間的變更不會儲存");

        private final String text;
        private final String folder;
        private final String meanwhile;

        Kind(final String text, final String folder, final String meanwhile) {
            this.text = text;
            this.folder = folder;
            this.meanwhile = meanwhile;
        }
    }

    private record Key(String world, Kind kind, int x, int z) {
        private static Key of(final ServerLevel level, final Kind kind, final int x, final int z) {
            return new Key(WorldUtil.getWorldName(level), kind, x, z);
        }

        @Override
        public String toString() {
            return "世界 '" + this.world + "' 區塊 (" + this.x + ", " + this.z + ") 的" + this.kind.text;
        }
    }

    // 已經回報過、還沒恢復的位置；值是「略過儲存」是否也回報過
    private static final Map<Key, AtomicBoolean> REPORTED = new ConcurrentHashMap<>();
    private static final LongAdder BLOCKED = new LongAdder();

    private record Warned(UUID player, String world, int x, int z) {}

    private static final Set<Warned> WARNED = ConcurrentHashMap.newKeySet();

    private LoadFailures() {}

    /** 任何執行緒都可以呼叫。同一個位置恢復之前只回報一次。 */
    public static void failed(final ServerLevel level, final Kind kind, final int x, final int z, final Throwable cause) {
        final Key key = Key.of(level, kind, x, z);
        if (REPORTED.size() >= MAX_REPORTED || REPORTED.putIfAbsent(key, new AtomicBoolean()) != null) {
            return;
        }
        final Path file = level.getServer().storageSource.getDimensionPath(level.dimension())
            .resolve(kind.folder).resolve("r." + (x >> 5) + "." + (z >> 5) + ".mca");
        LOGGER.error("{}讀取失敗，檔案是 {}。硬碟上的資料保持原樣，區塊卸載後再載入時會再讀一次；{}。"
            + "一直讀不出來時，請停止伺服器，再從備份還原這個檔案，或用區塊編輯工具刪除這一格。", key, file, kind.meanwhile, cause);
    }

    /** 讀取成功時呼叫。 */
    public static void loaded(final ServerLevel level, final Kind kind, final int x, final int z) {
        if (!REPORTED.isEmpty()) {
            final Key key = Key.of(level, kind, x, z);
            if (REPORTED.remove(key) != null) {
                LOGGER.info("{}已經恢復讀取，會照常儲存。", key);
            }
        }
    }

    /** 硬碟上沒有資料時呼叫。之前讀取失敗的話，代表標頭重建後找不到它，或是管理者刪除了那一格。 */
    public static void absent(final ServerLevel level, final Kind kind, final int x, final int z) {
        if (!REPORTED.isEmpty()) {
            final Key key = Key.of(level, kind, x, z);
            if (REPORTED.remove(key) != null) {
                LOGGER.warn("{}現在沒有資料，新的內容會照常儲存。", key);
            }
        }
    }

    /**
     * 區域檔改寫標頭之後呼叫。
     *
     * @param lost 之後會當成沒有資料的區塊，原本的內容只剩備份裡有
     */
    public static void headerRepaired(final Path file, final Path backup, final List<ChunkPos> lost) {
        if (lost.isEmpty()) {
            LOGGER.warn("區域檔 {} 的標頭有錯，已經重建，所有區塊都找回來了。改寫前的檔案備份成 {}", file, backup.getFileName());
            return;
        }
        LOGGER.error("區域檔 {} 的標頭有錯，已經重建。{} 個區塊找不回來，之後會當成沒有資料：{}。改寫前的檔案備份成 {}，要救回這些區塊，請停止伺服器後從備份還原。",
            file, lost.size(), list(lost.stream().map(pos -> "(" + pos.x() + ", " + pos.z() + ")").toList()), backup.getFileName());
    }

    /** 整個標頭被清空的區域檔處理完之後呼叫。實體與興趣點的內容沒有記錄位置，找不回來。 */
    public static void headerErased(final Path file, final Path backup, final int recovered) {
        LOGGER.error("區域檔 {} 的標頭整個是空的，但是後面還有內容。找回 {} 個區塊，其他的會當成沒有資料。原本的檔案備份成 {}，要救回來，請停止伺服器後從備份還原。",
            file, recovered, backup.getFileName());
    }

    /** 玩家放置或破壞方塊之後，在所在的區域呼叫。每個人在每個區塊只提醒一次。 */
    public static void changedBy(final ServerPlayer player, final ServerLevel level, final BlockPos pos) {
        if (REPORTED.isEmpty()) {
            return;
        }
        final ChunkAccess chunk = level.getChunkIfLoaded(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || !chunk.lightcone$loadFailed) {
            return;
        }
        if (WARNED.size() >= MAX_REPORTED) {
            WARNED.clear();
        }
        if (WARNED.add(new Warned(player.getUUID(), WorldUtil.getWorldName(level), chunk.locX, chunk.locZ))) {
            player.sendSystemMessage(Component.literal("這個區塊的存檔讀不出來，現在的地形是暫時的。你在這裡的變更不會儲存，請聯絡伺服器管理員。").withStyle(ChatFormatting.RED));
        }
    }

    /** 擋下一次寫入時呼叫。 */
    public static void blocked(final ServerLevel level, final Kind kind, final int x, final int z) {
        BLOCKED.increment();
        final Key key = Key.of(level, kind, x, z);
        final AtomicBoolean reported = REPORTED.get(key);
        if (reported != null && !reported.getAndSet(true)) {
            LOGGER.warn("略過儲存{}：記憶體裡的內容來自載入失敗。同一個位置不再重複提示。", key);
        }
    }

    /** 區塊因為 {@code forceNoSave} 不儲存時呼叫，原因可能是外掛取消儲存。 */
    public static void chunkNotSaved(final ServerLevel level, final ChunkAccess chunk) {
        if (chunk != null && chunk.lightcone$loadFailed && chunk.isUnsaved()) {
            blocked(level, Kind.CHUNK, chunk.locX, chunk.locZ);
        }
    }

    /**
     * 把載入失敗期間進到這個區塊的實體，加到硬碟上原有的實體後面。
     *
     * <p>建立實體途中失敗時，記憶體裡可能已經有一部分原有的實體，所以要略過 UUID 相同的。
     *
     * @param onDisk 已經轉換成目前版本；沒有資料時是 {@code null}
     * @param inMemory 會被改成合併後的結果
     */
    public static void mergeEntities(final CompoundTag onDisk, final CompoundTag inMemory) {
        if (onDisk == null) {
            return;
        }
        final ListTag merged = onDisk.getListOrEmpty("Entities");
        final java.util.Set<Tag> known = new java.util.HashSet<>();
        collectIds(merged, known);
        for (final Tag tag : inMemory.getListOrEmpty("Entities")) {
            if (!(tag instanceof CompoundTag entity) || !known.contains(entity.get("UUID"))) {
                merged.add(tag);
            }
        }
        inMemory.put("Entities", merged);
    }

    private static void collectIds(final ListTag entities, final java.util.Set<Tag> into) {
        for (final Tag tag : entities) {
            if (tag instanceof CompoundTag entity) {
                final Tag id = entity.get("UUID");
                if (id != null) {
                    into.add(id);
                }
                collectIds(entity.getListOrEmpty("Passengers"), into);
            }
        }
    }

    /** 合併時又讀取失敗，放棄寫入。這些實體只存在記憶體裡，卸載後就沒有了。 */
    public static void entitiesDropped(final ServerLevel level, final int x, final int z, final CompoundTag inMemory, final Throwable cause) {
        BLOCKED.increment();
        LOGGER.error("{}仍然讀不出來，無法合併，為了保留硬碟上的資料而放棄寫入。這段期間進來的 {} 個實體沒有存下來。",
            Key.of(level, Kind.ENTITIES, x, z), inMemory.getListOrEmpty("Entities").size(), cause);
    }

    /**
     * 這次啟動之後讀取失敗、還沒恢復的區塊，包含已經卸載的。
     *
     * @param where 前幾個位置，已經排好格式
     */
    public record Status(int chunks, String where, long blocked) {}

    public static Status status() {
        final TreeMap<String, String> chunks = new TreeMap<>();
        for (final Key key : REPORTED.keySet()) {
            chunks.merge(key.world + " (" + key.x + ", " + key.z + ")", key.kind.text, (a, b) -> a + "與" + b);
        }
        return new Status(chunks.size(), list(chunks.entrySet().stream().map(entry -> entry.getKey() + " 的" + entry.getValue()).toList()), BLOCKED.sum());
    }

    /** 關閉伺服器時所有內容都存檔之後呼叫。 */
    public static void logSummary() {
        final Status status = status();
        if (status.chunks != 0) {
            LOGGER.error("有 {} 個區塊讀取失敗，這次執行期間的變更沒有儲存，硬碟上的資料保持原樣：{}。請從備份還原，或刪除這些區塊，否則下次啟動還是一樣。", status.chunks, status.where);
        }
    }

    private static String list(final List<String> all) {
        return String.join("、", all.subList(0, Math.min(LISTED, all.size()))) + (all.size() > LISTED ? "…" : "");
    }
}
