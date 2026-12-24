package lightcone.container;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import com.google.common.collect.MapMaker;
import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32C;
import lightcone.config.LightConeConfig;
import lightcone.world.LoadFailures;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 從區塊載入的容器內容。先保留壓縮過的 NBT，第一次有人讀寫任何一格才解析；沒解析過就存檔時，還原成 NBT 交給原本的寫檔流程。
 *
 * <p>容器持有的清單就是這個物件，除了問大小之外的操作都會先解析，沒有辦法繞過。
 *
 * <p>只有區塊載入會延後，只有區塊存檔會跳過解析。其他載入（{@code /data}、{@code /clone}、外掛快照）和存檔都照原本的方式。
 *
 * <p>解析由擁有該區域的執行緒執行。其他執行緒讀到時會在同一把鎖內完成同樣的解析，看到的一定是完整的清單。
 */
public final class LazyItems extends NonNullList<ItemStack> {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final boolean ENABLED = LightConeConfig.get().memory.lazyContainers();
    /** 比對模式：載入時另外當場解析一份，之後每次解析與存檔都和它比較。會抵消全部效益，只用來測試。 */
    private static final boolean VERIFY = Boolean.getBoolean("lightcone.lazy-containers.verify");
    private static final Map<LazyItems, NonNullList<ItemStack>> EXPECTED = new MapMaker().weakKeys().makeMap();

    public static final LongAdder DEFERRED = new LongAdder();
    public static final LongAdder DECODED = new LongAdder();
    public static final LongAdder STORED = new LongAdder();
    public static final LongAdder FOREIGN_THREAD = new LongAdder();
    public static final LongAdder DAMAGED = new LongAdder();
    public static final LongAdder MISMATCHED = new LongAdder();

    private enum ChunkIo { LOADING, SAVING }

    private static final ThreadLocal<@Nullable ChunkIo> CHUNK_IO = new ThreadLocal<>();

    /** 保留的內容和硬碟上的都讀不出來。所在的區塊不可以再存檔。 */
    private record Unreadable(NonNullList<ItemStack> shown) {}

    private final BlockEntity owner;
    private final HolderLookup.Provider registries;
    /** 還沒解析時是位元組，解析後是完整的清單。只用一個欄位，才不會有人看到填到一半的內容。 */
    private volatile Object state;
    private final int length;
    private final int checksum;
    private final short size;
    /** 可以遠大於格子數：外部工具可能把同一格寫很多次，以最後一次為準。 */
    private final int entries;

    private LazyItems(final BlockEntity owner, final HolderLookup.Provider registries, final byte[] packed, final int size, final int entries) {
        super(null, ItemStack.EMPTY);
        this.owner = owner;
        this.registries = registries;
        this.length = packed.length;
        this.checksum = checksum(packed);
        this.size = (short) size;
        this.entries = entries;
        this.state = packed;
    }

    /** 之後在這條執行緒載入的容器可以延後解析，直到 {@link #endChunkIo()}。 */
    public static void beginChunkLoad() {
        if (ENABLED) {
            CHUNK_IO.set(ChunkIo.LOADING);
        }
    }

    /** 之後在這條執行緒儲存的容器可以不解析，直到 {@link #endChunkIo()}。 */
    public static void beginChunkSave() {
        if (ENABLED) {
            CHUNK_IO.set(ChunkIo.SAVING);
        }
    }

    public static void endChunkIo() {
        if (ENABLED) {
            CHUNK_IO.remove();
        }
    }

    /** @return 延後解析的清單；應該當場解析時是 null */
    public static @Nullable NonNullList<ItemStack> load(final BlockEntity owner, final ValueInput input, final int size) {
        if (!ENABLED || CHUNK_IO.get() != ChunkIo.LOADING || !(input instanceof final TagValueInput tagInput)
            || !(tagInput.input.get(ContainerHelper.TAG_ITEMS) instanceof final ListTag raw) || raw.isEmpty()
            || owner instanceof final RandomizableContainer container && container.getLootTable() != null) {
            return null;
        }
        final byte[] packed;
        try {
            packed = PackedNbt.pack(raw);
            if (!PackedNbt.unpack(packed).equals(raw)) {
                throw new IllegalStateException("Packed items differ from the original");
            }
        } catch (final UnsupportedOperationException ex) {
            return null;
        } catch (final Throwable ex) {
            // 丟出去會讓這個容器從世界上消失。字串表初始化失敗過一次之後，每次都會是 NoClassDefFoundError
            LOGGER.error("Could not keep the items of {} at {} packed, loading them now", owner.getNameForReporting(), owner.getBlockPos(), ex);
            return null;
        }
        final LazyItems items = new LazyItems(owner, input.lookup(), packed, size, raw.size());
        if (VERIFY) {
            EXPECTED.put(items, items.parse(raw));
        }
        DEFERRED.increment();
        return items;
    }

    /** @return 是否已經寫入；false 代表要照原本的方式儲存 */
    public static boolean save(final ValueOutput output, final NonNullList<ItemStack> items) {
        if (!(items instanceof final LazyItems lazy) || CHUNK_IO.get() != ChunkIo.SAVING || !(output instanceof final TagValueOutput tagOutput)) {
            return false;
        }
        final Object state = lazy.state;
        if (state instanceof NonNullList<?>) {
            return false;
        }
        final ListTag raw = state instanceof final byte[] packed ? lazy.restore(packed) : null;
        if (raw == null) {
            // 讓整個區塊停止儲存，硬碟上原本的內容才不會被蓋掉。之後的自動存檔會略過它，不必每次重試
            lazy.stopSavingChunk();
            throw new IllegalStateException("Items of " + lazy.owner.getNameForReporting() + " at " + lazy.owner.getBlockPos() + " are unreadable, not saving this chunk");
        }
        if (VERIFY) {
            lazy.verify("save", lazy.parse(raw));
        }
        tagOutput.buildResult().put(ContainerHelper.TAG_ITEMS, raw);
        STORED.increment();
        return true;
    }

    /**
     * 清單要換到另一個容器時用。延後解析的內容記著原本的位置，損壞時要靠它從硬碟找回，不可以跟著搬走。
     *
     * @return 解析後的清單；內容讀不出來時是 null，這時不可以搬動
     */
    @SuppressWarnings("unchecked")
    public static @Nullable NonNullList<ItemStack> detach(final NonNullList<ItemStack> items) {
        if (!(items instanceof final LazyItems lazy)) {
            return items;
        }
        lazy.items();
        return lazy.state instanceof final NonNullList<?> decoded ? (NonNullList<ItemStack>) decoded : null;
    }

    @SuppressWarnings("unchecked")
    private NonNullList<ItemStack> items() {
        return this.state instanceof final NonNullList<?> items ? (NonNullList<ItemStack>) items : this.decode();
    }

    /** 記憶體不足或堆疊溢位時直接往外丟，保留的內容不變：之後可以再試，存檔也不受影響。 */
    @SuppressWarnings("unchecked")
    private synchronized NonNullList<ItemStack> decode() {
        final Object state = this.state;
        if (state instanceof final NonNullList<?> items) {
            return (NonNullList<ItemStack>) items; // 等鎖的期間已經由別的執行緒解析
        }
        if (state instanceof final Unreadable unreadable) {
            return unreadable.shown;
        }
        if (this.owner.getLevel() != null && !TickThread.isTickThreadFor(this.owner.getLevel(), this.owner.getBlockPos())) {
            FOREIGN_THREAD.increment();
        }
        final ListTag raw = this.restore((byte[]) state);
        if (raw == null) {
            final NonNullList<ItemStack> shown = NonNullList.withSize(this.size, ItemStack.EMPTY);
            this.state = new Unreadable(shown);
            this.stopSavingChunk();
            return shown;
        }
        final NonNullList<ItemStack> decoded = this.parse(raw);
        if (VERIFY) {
            this.verify("access", decoded);
        }
        this.state = decoded; // 填完才換上
        DECODED.increment();
        return decoded;
    }

    private NonNullList<ItemStack> parse(final ListTag raw) {
        final NonNullList<ItemStack> decoded = NonNullList.withSize(this.size, ItemStack.EMPTY);
        try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(this.owner.problemPath(), LOGGER)) {
            try {
                ContainerHelper.loadAllItems(this.input(reporter, raw), decoded);
            } catch (final RuntimeException ex) {
                // 當場解析時，這種例外會讓整個方塊實體消失。這裡改成逐項解析，只少掉壞的那幾項，並把它們的內容留在記錄裡。
                LOGGER.error("Failed to load the items of {} at {}, loading them one by one", this.owner.getNameForReporting(), this.owner.getBlockPos(), ex);
                decoded.clear();
                for (final Tag entry : raw) {
                    final ListTag single = new ListTag();
                    single.add(entry);
                    try {
                        ContainerHelper.loadAllItems(this.input(reporter, single), decoded);
                    } catch (final RuntimeException unreadable) {
                        LOGGER.error("Discarding an unreadable item of {} at {}: {}", this.owner.getNameForReporting(), this.owner.getBlockPos(), entry, unreadable);
                    }
                }
            }
        }
        return decoded;
    }

    private ValueInput input(final ProblemReporter reporter, final ListTag raw) {
        final CompoundTag tag = new CompoundTag();
        tag.put(ContainerHelper.TAG_ITEMS, raw);
        return TagValueInput.create(reporter, this.registries, tag);
    }

    private static int checksum(final byte[] bytes) {
        final CRC32C crc = new CRC32C();
        crc.update(bytes, 0, bytes.length);
        return (int) crc.getValue();
    }

    /** 核對後還原成 NBT。對不上時改用硬碟上的內容：沒有人碰過，兩邊一定相同。都讀不出來才回傳 null。 */
    private @Nullable ListTag restore(final byte[] packed) {
        Throwable failure = null;
        if (packed.length == this.length && checksum(packed) == this.checksum) {
            try {
                final ListTag raw = PackedNbt.unpack(packed);
                if (raw.size() == this.entries) {
                    return raw;
                }
            } catch (final RuntimeException ex) {
                failure = ex;
            }
        }
        DAMAGED.increment();
        try {
            final ListTag raw = this.readFromDisk();
            if (raw != null) {
                LOGGER.error("The kept items of {} at {} were damaged in memory, using the ones on disk", this.owner.getNameForReporting(), this.owner.getBlockPos(), failure);
                return raw;
            }
        } catch (final Exception ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        LOGGER.error("The kept items of {} at {} were damaged in memory and could not be read from disk either", this.owner.getNameForReporting(), this.owner.getBlockPos(), failure);
        return null;
    }

    private @Nullable ListTag readFromDisk() throws Exception {
        if (!(this.owner.getLevel() instanceof final ServerLevel level)) {
            return null;
        }
        final BlockPos pos = this.owner.getBlockPos();
        final CompoundTag stored = MoonriseRegionFileIO.loadData(level, pos.getX() >> 4, pos.getZ() >> 4, MoonriseRegionFileIO.RegionFileType.CHUNK_DATA, Priority.BLOCKING);
        if (stored == null) {
            return null;
        }
        // 還在寫入的資料會直接交出原本的物件，升級前先複製
        final CompoundTag chunk = level.getChunkSource().chunkMap.upgradeChunkTag(stored.copy());
        for (final Tag tag : chunk.getListOrEmpty("block_entities")) {
            if (tag instanceof final CompoundTag entity && pos.equals(BlockEntity.getPosFromTag(null, entity))
                && entity.get(ContainerHelper.TAG_ITEMS) instanceof final ListTag raw && raw.size() == this.entries) {
                return raw;
            }
        }
        return null;
    }

    private void stopSavingChunk() {
        if (this.owner.getLevel() instanceof final ServerLevel level) {
            final BlockPos pos = this.owner.getBlockPos();
            final ChunkAccess chunk = level.getChunkIfLoaded(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk != null) {
                chunk.lightcone$loadFailed = true;
            }
            LoadFailures.failed(level, LoadFailures.Kind.CHUNK, pos.getX() >> 4, pos.getZ() >> 4, new IllegalStateException("Unreadable items of " + this.owner.getNameForReporting() + " at " + pos));
        }
    }

    private void verify(final String when, final NonNullList<ItemStack> actual) {
        final NonNullList<ItemStack> expected = EXPECTED.get(this);
        boolean same = expected.size() == actual.size();
        for (int slot = 0; same && slot < expected.size(); slot++) {
            same = ItemStack.matches(expected.get(slot), actual.get(slot));
        }
        if (!same || !this.encode(expected).equals(this.encode(actual))) {
            MISMATCHED.increment();
            LOGGER.error("Lazy items mismatch ({}) in {} at {}: expected {}, got {}", when, this.owner.getNameForReporting(), this.owner.getBlockPos(), expected, actual);
        }
    }

    private CompoundTag encode(final NonNullList<ItemStack> items) {
        final TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, this.registries);
        ContainerHelper.saveAllItems(output, items);
        return output.buildResult();
    }

    @Override
    public ItemStack get(final int index) {
        return this.items().get(index);
    }

    @Override
    public ItemStack set(final int index, final ItemStack element) {
        return this.items().set(index, element);
    }

    @Override
    public void add(final int index, final ItemStack element) {
        this.items().add(index, element);
    }

    @Override
    public ItemStack remove(final int index) {
        return this.items().remove(index);
    }

    @Override
    public int size() {
        return this.size;
    }

    @Override
    public void clear() {
        this.items().clear();
    }
}
