package lightcone.container;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.bukkit.support.RegistryHelper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/** 每項測試都拿「當場解析」的容器當標準答案，延後解析的容器必須一模一樣。 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LazyItemsTest {

    private static final BlockPos POS = new BlockPos(1, 2, 3);
    private static RegistryAccess registries;
    private static ItemSamples samples;

    @BeforeAll
    static void setup() {
        System.setProperty("lightcone.lazy-containers.verify", "true"); // 要在 LazyItems 載入前設定
        RegistryHelper.setup(FeatureFlags.VANILLA_SET);
        registries = RegistryHelper.registryAccess();
        samples = new ItemSamples(registries);
    }

    private static BlockState[] states() {
        return new BlockState[]{Blocks.CHEST.defaultBlockState(), Blocks.TRAPPED_CHEST.defaultBlockState(), Blocks.BARREL.defaultBlockState(), Blocks.SHULKER_BOX.defaultBlockState()};
    }

    private static CompoundTag tag(final BlockState state, final NonNullList<ItemStack> items) {
        final BlockEntity entity = ((net.minecraft.world.level.block.EntityBlock) state.getBlock()).newBlockEntity(POS, state);
        for (int slot = 0; slot < items.size(); slot++) {
            ((BaseContainerBlockEntity) entity).setItem(slot, items.get(slot).copy());
        }
        return entity.saveWithFullMetadata(registries);
    }

    private static BaseContainerBlockEntity eager(final BlockState state, final CompoundTag tag) {
        return (BaseContainerBlockEntity) BlockEntity.loadStatic(POS, state, tag, registries);
    }

    /** 和區塊載入走同一條路，並確認真的延後了。 */
    private static BaseContainerBlockEntity deferred(final BlockState state, final CompoundTag tag) {
        final long before = LazyItems.DEFERRED.sum();
        LazyItems.beginChunkLoad();
        try {
            return (BaseContainerBlockEntity) BlockEntity.loadStatic(POS, state, tag, registries);
        } finally {
            LazyItems.endChunkIo();
            assertEquals(before + 1, LazyItems.DEFERRED.sum(), "沒有延後解析");
        }
    }

    private static CompoundTag chunkSave(final BlockEntity entity) {
        LazyItems.beginChunkSave();
        try {
            return entity.saveWithFullMetadata(registries);
        } finally {
            LazyItems.endChunkIo();
        }
    }

    private static NonNullList<ItemStack> fill(final long seed) {
        return samples.fill(new Random(seed), seed % 3 == 0);
    }

    private static void assertSameContents(final BaseContainerBlockEntity expected, final BaseContainerBlockEntity actual, final String what) {
        // 先比較存檔內容，才抓得到「讀起來對、存下去錯」
        assertEquals(expected.saveWithFullMetadata(registries), chunkSave(actual), what + "：區塊存檔不同");
        assertEquals(expected.saveWithFullMetadata(registries), actual.saveWithFullMetadata(registries), what + "：完整存檔不同");
        for (int slot = 0; slot < expected.getContainerSize(); slot++) {
            assertTrue(ItemStack.matches(expected.getItem(slot), actual.getItem(slot)), what + "：第 " + slot + " 格不同");
        }
    }

    @Test
    void untouchedContainerIsSavedWithoutDecoding() {
        for (final BlockState state : states()) {
            for (int seed = 0; seed < 30; seed++) {
                final CompoundTag tag = tag(state, fill(seed));
                final CompoundTag original = tag.copy();
                final BaseContainerBlockEntity entity = deferred(state, tag);
                final long decoded = LazyItems.DECODED.sum();
                assertEquals(27, entity.getContainerSize());
                assertEquals(original, chunkSave(entity));
                assertEquals(original, chunkSave(entity), "連續存檔兩次");
                assertEquals(decoded, LazyItems.DECODED.sum(), "存檔不應該解析");
                assertSameContents(eager(state, original), entity, "seed " + seed);
            }
        }
    }

    /** 外部工具可能把同一格寫很多次。項目數超過 32,767 時也要讀得回來。 */
    @Test
    void entriesMayExceedShortRange() {
        final BlockState state = Blocks.CHEST.defaultBlockState();
        for (final int count : new int[]{32_767, 32_768, 65_536, 65_563}) {
            final CompoundTag tag = tag(state, fill(count));
            final ListTag few = tag.getListOrEmpty(ContainerHelper.TAG_ITEMS);
            final ListTag many = new ListTag();
            for (int i = 0; i < count; i++) {
                many.add(few.get(i % few.size()).copy());
            }
            tag.put(ContainerHelper.TAG_ITEMS, many);
            final CompoundTag original = tag.copy();
            final BaseContainerBlockEntity entity = deferred(state, tag);
            assertEquals(original, chunkSave(entity), count + " 項：沒有碰過時存檔不同");
            entity.getItem(0);
            assertSameContents(eager(state, original), entity, count + " 項");
        }
    }

    /** 每一條存取路徑都當作「第一個碰到容器的人」跑一次。 */
    @Test
    void everyAccessPathDecodesFirst() {
        final ItemStack extra = new ItemStack(Items.DIAMOND, 7);
        final Map<String, Consumer<BaseContainerBlockEntity>> paths = new LinkedHashMap<>();
        paths.put("getItem", entity -> entity.getItem(0).shrink(1));
        paths.put("getItem 非第一格", entity -> entity.getItem(13).grow(1));
        paths.put("setItem", entity -> entity.setItem(5, extra.copy()));
        paths.put("removeItem", entity -> entity.removeItem(3, 1));
        paths.put("removeItemNoUpdate", entity -> entity.removeItemNoUpdate(3));
        paths.put("isEmpty", entity -> assertEquals(false, entity.isEmpty()));
        paths.put("clearContent", BaseContainerBlockEntity::clearContent);
        paths.put("getContents（外掛）", entity -> entity.getContents().set(9, extra.copy()));
        paths.put("getContents 走訪", entity -> assertTrue(entity.getContents().stream().anyMatch(item -> !item.isEmpty())));
        paths.put("比較器", entity -> assertNotEquals(0, AbstractContainerMenu.getRedstoneSignalFromContainer(entity)));
        paths.put("複製到物品", entity -> assertNotEquals(ItemContainerContents.EMPTY, entity.collectComponents().get(DataComponents.CONTAINER)));
        paths.put("從物品放置", entity -> {
            final ItemStack stack = new ItemStack(Items.SHULKER_BOX);
            stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(extra)));
            entity.applyComponentsFromItemStack(stack);
        });
        paths.put("/data 讀取", entity -> entity.saveWithFullMetadata(registries).remove("Items"));
        paths.put("/data 修改失敗", entity -> entity.saveWithFullMetadata(registries).getList("Items").orElseThrow().getCompound(0).orElseThrow().putInt("count", 99));
        paths.put("/clone 覆蓋", entity -> entity.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, tag(entity.getBlockState(), fill(777)))));
        paths.put("/clone 清空", entity -> entity.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, new CompoundTag())));
        paths.put("結構方塊", entity -> entity.saveWithId(TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries)));
        paths.put("大箱子", entity -> new CompoundContainer(entity, entity).setItem(30, extra.copy()));
        paths.put("外掛快照寫回", entity -> {
            final BaseContainerBlockEntity snapshot = eager(entity.getBlockState(), entity.saveWithFullMetadata(registries));
            snapshot.setItem(1, extra.copy());
            entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, registries, snapshot.saveWithFullMetadata(registries)));
        });
        for (final BlockState state : states()) {
            for (final Map.Entry<String, Consumer<BaseContainerBlockEntity>> path : paths.entrySet()) {
                // 內容每格都有東西，漏掉解析一定看得出來
                final CompoundTag tag = tag(state, samples.fill(new Random(path.getKey().hashCode()), true));
                final BaseContainerBlockEntity expected = eager(state, tag.copy());
                final BaseContainerBlockEntity actual = deferred(state, tag);
                path.getValue().accept(expected);
                path.getValue().accept(actual);
                assertSameContents(expected, actual, state + " " + path.getKey());
            }
        }
    }

    @Test
    void swappingChestHalvesKeepsBothContents() {
        final BlockState state = Blocks.CHEST.defaultBlockState();
        final CompoundTag one = tag(state, fill(1));
        final CompoundTag two = tag(state, fill(2));
        final ChestBlockEntity first = (ChestBlockEntity) deferred(state, one.copy());
        final ChestBlockEntity second = (ChestBlockEntity) deferred(state, two.copy());
        ChestBlockEntity.swapContents(first, second);
        assertSameContents(eager(state, two), first, "第一個");
        assertSameContents(eager(state, one), second, "第二個");
    }

    /** 對調後的清單不可以還記著另一個箱子的位置；有一邊讀不出來時，兩邊都不可以動。 */
    @Test
    void swappingChestHalvesNeverMovesKeptContents() throws Exception {
        final BlockState state = Blocks.CHEST.defaultBlockState();
        final CompoundTag two = tag(state, fill(2));
        final ChestBlockEntity first = (ChestBlockEntity) deferred(state, tag(state, fill(1)));
        final ChestBlockEntity second = (ChestBlockEntity) deferred(state, two.copy());
        ChestBlockEntity.swapContents(first, second);
        assertTrue(!(first.getContents() instanceof LazyItems) && !(second.getContents() instanceof LazyItems));

        for (final boolean damagedFirst : new boolean[]{true, false}) {
            final ChestBlockEntity damaged = (ChestBlockEntity) deferred(state, tag(state, fill(1)));
            final ChestBlockEntity intact = (ChestBlockEntity) deferred(state, two.copy());
            bytes(kept(damaged))[5] ^= 1;
            ChestBlockEntity.swapContents(damagedFirst ? damaged : intact, damagedFirst ? intact : damaged);
            DAMAGED_ON_PURPOSE.increment();
            assertThrows(IllegalStateException.class, () -> chunkSave(damaged));
            assertSameContents(eager(state, two), intact, "沒壞的那一個");
        }
    }

    /** 只有區塊存檔可以跳過解析。{@code /data}、{@code /clone} 和快照要看到解析後的內容，不可以帶出讀不懂的項目。 */
    @Test
    void onlyChunkSavesSkipDecoding() {
        for (final BlockState state : states()) {
            final CompoundTag tag = tag(state, fill(3));
            tag.getList("Items").orElseThrow().getCompound(0).orElseThrow().putString("id", "minecraft:no_such_item");
            final CompoundTag expected = eager(state, tag.copy()).saveWithFullMetadata(registries);
            assertEquals(expected, deferred(state, tag).saveWithFullMetadata(registries));
        }
    }

    /** 隨機操作、存檔、重新載入，延後與當場解析的兩個容器每一步都要相同。 */
    @Test
    void randomOperationsAndReloadsConserveItems() {
        int raw = 0;
        for (int seed = 0; seed < 200; seed++) {
            final Random random = new Random(seed);
            final BlockState state = states()[seed % 4];
            final CompoundTag tag = tag(state, fill(seed + 1000));
            BaseContainerBlockEntity expected = eager(state, tag.copy());
            BaseContainerBlockEntity actual = expected.isEmpty() ? eager(state, tag) : deferred(state, tag);
            for (int cycle = 0; cycle < 25; cycle++) {
                for (int step = random.nextInt(4); step > 0; step--) {
                    final int kind = random.nextInt(5);
                    final int slot = random.nextInt(27);
                    final int count = 1 + random.nextInt(20);
                    final ItemStack item = samples.make(random, false);
                    for (final BaseContainerBlockEntity entity : List.of(expected, actual)) {
                        switch (kind) {
                            case 0 -> entity.setItem(slot, item.copy());
                            case 1 -> entity.removeItem(slot, count);
                            case 2 -> entity.getContents().set(slot, item.copy());
                            case 3 -> entity.collectComponents();
                            default -> entity.removeItemNoUpdate(slot);
                        }
                    }
                }
                final long before = LazyItems.STORED.sum();
                final CompoundTag saved = chunkSave(actual);
                raw += (int) (LazyItems.STORED.sum() - before);
                final CompoundTag expectedSave = expected.saveWithFullMetadata(registries);
                assertEquals(expectedSave, saved, "seed " + seed + " 第 " + cycle + " 輪");
                if (random.nextBoolean()) {
                    continue; // 存檔後繼續使用同一個容器
                }
                expected = eager(state, expectedSave.copy());
                actual = expected.isEmpty() ? eager(state, saved) : deferred(state, saved);
            }
            assertSameContents(expected, actual, "seed " + seed);
        }
        assertTrue(raw > 500, "沒有解析就存檔的次數太少：" + raw);
    }

    /** 壞掉的資料：讀到的結果與當場解析相同；沒人碰過就原樣留在檔案裡。 */
    @Test
    void brokenEntriesBehaveLikeEagerDecoding() {
        for (final BlockState state : states()) {
            final CompoundTag tag = tag(state, fill(3));
            final ListTag items = tag.getList("Items").orElseThrow();
            final CompoundTag unknown = items.getCompound(0).orElseThrow().copy();
            unknown.putString("id", "minecraft:no_such_item");
            final CompoundTag outside = items.getCompound(1).orElseThrow().copy();
            outside.putInt("Slot", 200);
            final CompoundTag noCount = items.getCompound(2).orElseThrow().copy();
            noCount.putInt("count", 0);
            final CompoundTag duplicate = new CompoundTag();
            duplicate.putInt("Slot", 4);
            duplicate.putString("id", "minecraft:diamond");
            duplicate.putInt("count", 3);
            items.add(unknown);
            items.add(outside);
            items.add(noCount);
            items.add(duplicate);
            items.add(StringTag.valueOf("bad"));
            items.add(IntTag.valueOf(1));
            final CompoundTag original = tag.copy();
            final BaseContainerBlockEntity actual = deferred(state, tag);
            assertEquals(original, chunkSave(actual), "沒碰過時要保留壞掉的項目");
            final BaseContainerBlockEntity expected = eager(state, original);
            for (int slot = 0; slot < 27; slot++) {
                assertTrue(ItemStack.matches(expected.getItem(slot), actual.getItem(slot)), "第 " + slot + " 格");
            }
            assertSameContents(expected, actual, "解析後");
        }
    }

    /** 交給非同步寫檔的 NBT 在容器被修改後不能跟著變。 */
    @Test
    void savedTagIsNotAffectedByLaterChanges() {
        for (final BlockState state : states()) {
            final CompoundTag tag = tag(state, samples.fill(new Random(9), true));
            final CompoundTag original = tag.copy();
            final BaseContainerBlockEntity entity = deferred(state, tag);
            final CompoundTag saved = chunkSave(entity);
            entity.saveWithFullMetadata(registries).getList("Items").orElseThrow().clear();
            for (final ItemStack item : new ArrayList<>(entity.getContents())) {
                item.setCount(1);
                item.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("改過"));
            }
            entity.clearContent();
            assertEquals(original, saved);
        }
    }

    /** 多條執行緒同時第一次讀取：都要看到完整且是同一份的清單，存檔也要完整。 */
    @Test
    void concurrentFirstReadersSeeOneCompleteList() throws Exception {
        final int readers = 4;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CyclicBarrier barrier = new CyclicBarrier(readers + 1);
        final int rounds = 1500;
        final BaseContainerBlockEntity[] current = new BaseContainerBlockEntity[1];
        final Object[][] seen = new Object[1][];
        final CompoundTag[] wanted = new CompoundTag[1];
        final CountDownLatch done = new CountDownLatch(readers);
        for (int id = 0; id < readers; id++) {
            final int reader = id;
            final Thread thread = new Thread(() -> {
                try {
                    for (int round = 0; round < rounds; round++) {
                        barrier.await();
                        try {
                            if (reader == 0) {
                                assertEquals(wanted[0], chunkSave(current[0]), "存檔讀到不完整的內容");
                            }
                            final List<ItemStack> list = current[0].getContents();
                            int filled = 0;
                            for (final ItemStack item : list) {
                                filled += item.isEmpty() ? 0 : 1;
                            }
                            assertEquals(27, filled, "看到半填的容器");
                            seen[0][reader] = list.get(0);
                        } catch (final Throwable ex) {
                            failure.compareAndSet(null, ex);
                        }
                        barrier.await();
                    }
                } catch (final Exception ex) {
                    failure.compareAndSet(null, ex);
                } finally {
                    done.countDown();
                }
            });
            thread.setDaemon(true);
            thread.start();
        }
        final BlockState state = Blocks.BARREL.defaultBlockState();
        final NonNullList<ItemStack> full = NonNullList.withSize(27, ItemStack.EMPTY);
        for (int slot = 0; slot < 27; slot++) {
            full.set(slot, samples.gear(new Random(slot)));
        }
        final CompoundTag tag = tag(state, full);
        for (int round = 0; round < rounds; round++) {
            current[0] = deferred(state, tag);
            wanted[0] = tag;
            seen[0] = new Object[readers];
            barrier.await();
            barrier.await();
            for (final Object list : seen[0]) {
                if (failure.get() == null && list != seen[0][0]) {
                    failure.set(new AssertionError("解析了兩次，兩條執行緒拿到不同的清單"));
                }
            }
        }
        done.await();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    void lootTableContainersAreNotDeferred() {
        final BlockState state = Blocks.CHEST.defaultBlockState();
        final CompoundTag tag = tag(state, fill(5));
        tag.putString("LootTable", "minecraft:chests/simple_dungeon");
        final long before = LazyItems.DEFERRED.sum();
        LazyItems.beginChunkLoad();
        final BlockEntity entity;
        try {
            entity = BlockEntity.loadStatic(POS, state, tag.copy(), registries);
        } finally {
            LazyItems.endChunkIo();
        }
        assertNotNull(entity);
        assertEquals(before, LazyItems.DEFERRED.sum());
        assertEquals(eager(state, tag).saveWithFullMetadata(registries), chunkSave(entity));
    }

    @Test
    @Order(Integer.MAX_VALUE) // 檢查前面所有測試累積的次數
    void verificationFoundNoDifference() {
        assertEquals(0, LazyItems.MISMATCHED.sum());
        assertEquals(DAMAGED_ON_PURPOSE.sum(), LazyItems.DAMAGED.sum());
    }

    private static LazyItems kept(final BaseContainerBlockEntity entity) {
        return (LazyItems) entity.getContents();
    }

    private static final java.util.concurrent.atomic.LongAdder DAMAGED_ON_PURPOSE = new java.util.concurrent.atomic.LongAdder();

    private static byte[] bytes(final LazyItems items) throws Exception {
        final java.lang.reflect.Field state = LazyItems.class.getDeclaredField("state");
        state.setAccessible(true);
        return (byte[]) state.get(items);
    }

    /** 保留的內容壞掉又沒有硬碟可以讀：不可以存成空箱子，也不可以存成錯的內容。 */
    @Test
    void damagedContentsAreNeverSaved() throws Exception {
        final BlockState state = Blocks.BARREL.defaultBlockState();
        final Random random = new Random(1);
        for (int round = 0; round < 300; round++) {
            final BaseContainerBlockEntity entity = deferred(state, tag(state, fill(round)));
            final byte[] bytes = bytes(kept(entity));
            bytes[random.nextInt(bytes.length)] ^= (byte) (1 << random.nextInt(8));
            assertThrows(IllegalStateException.class, () -> chunkSave(entity));
            assertTrue(entity.isEmpty());
            entity.setItem(0, new ItemStack(Items.DIAMOND));
            assertThrows(IllegalStateException.class, () -> chunkSave(entity), "取用之後");
            DAMAGED_ON_PURPOSE.add(2);
        }
    }

    /** 堆疊用完時往外丟，內容不變，之後還能取用。 */
    @Test
    void runningOutOfStackKeepsTheContents() throws Exception {
        final BlockState state = Blocks.BARREL.defaultBlockState();
        ItemStack nested = new ItemStack(Items.DIAMOND, 5);
        for (int depth = 0; depth < 20; depth++) {
            final ItemStack bundle = new ItemStack(Items.SHULKER_BOX);
            bundle.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(nested)));
            nested = bundle;
        }
        final NonNullList<ItemStack> items = NonNullList.withSize(27, ItemStack.EMPTY);
        items.set(3, nested);
        final CompoundTag tag = tag(state, items);
        final BaseContainerBlockEntity entity = deferred(state, tag.copy());
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread thread = new Thread(null, () -> exhaust(entity, thrown), "small stack", 512 << 10);
        thread.start();
        thread.join();
        assertTrue(thrown.get() instanceof StackOverflowError, "沒有用完堆疊：" + thrown.get());
        assertEquals(tag, chunkSave(entity));
        assertSameContents(eager(state, tag), entity, "堆疊溢位之後");
    }

    /** 遞迴到快用完時才取用，每退一層再試一次，直到成功為止。 */
    private static boolean exhaust(final BaseContainerBlockEntity entity, final AtomicReference<Throwable> thrown) {
        boolean done;
        try {
            done = exhaust(entity, thrown);
        } catch (final StackOverflowError ex) {
            done = false;
        }
        if (!done) {
            try {
                entity.getItem(3);
                return true;
            } catch (final StackOverflowError ex) {
                thrown.set(ex);
                return false;
            }
        }
        return true;
    }

    /** 太深的內容不延後，和原本一樣當場解析。 */
    @Test
    void veryDeepContentsAreLoadedNormally() {
        final BlockState state = Blocks.BARREL.defaultBlockState();
        final CompoundTag tag = tag(state, fill(8));
        CompoundTag deep = new CompoundTag();
        for (int depth = 0; depth < 150; depth++) {
            final CompoundTag outer = new CompoundTag();
            outer.put("a", deep);
            deep = outer;
        }
        final CompoundTag components = new CompoundTag();
        components.put("minecraft:custom_data", deep);
        tag.getList("Items").orElseThrow().getCompound(0).orElseThrow().put("components", components);
        final long before = LazyItems.DEFERRED.sum();
        LazyItems.beginChunkLoad();
        final BlockEntity entity;
        try {
            entity = BlockEntity.loadStatic(POS, state, tag, registries);
        } finally {
            LazyItems.endChunkIo();
        }
        assertEquals(before, LazyItems.DEFERRED.sum());
        assertEquals(tag, chunkSave(entity));
    }

    /** 保留的內容和載入用的 NBT、存檔交出的 NBT 都沒有共用，任何一邊被修改都不影響別人。 */
    @Test
    void keptContentsShareNothing() {
        final BlockState state = Blocks.CHEST.defaultBlockState();
        final CompoundTag tag = tag(state, samples.fill(new Random(4), true));
        final CompoundTag original = tag.copy();
        final BaseContainerBlockEntity entity = deferred(state, tag);
        tag.getList("Items").orElseThrow().getCompound(0).orElseThrow().putInt("count", 99);
        chunkSave(entity).getList("Items").orElseThrow().clear();
        assertEquals(original, chunkSave(entity));
        assertSameContents(eager(state, original), entity, "修改別份之後");
    }
}
