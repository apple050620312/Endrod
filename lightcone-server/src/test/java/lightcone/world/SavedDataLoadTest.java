package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.mojang.serialization.Codec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 外掛的建構與解析途中又讀取資料，或好幾條執行緒同時第一次讀取。 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SavedDataLoadTest {

    private static final class Data extends SavedData {
        final int value;

        Data(final int value) {
            this.value = value;
        }
    }

    @TempDir
    Path directory;
    private SavedDataStorage storage;
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void open() throws IOException {
        Files.createDirectories(this.directory.resolve("minecraft"));
        this.storage = new SavedDataStorage(this.directory, DataFixers.getDataFixer(), HolderLookup.Provider.create(Stream.empty()));
    }

    @AfterEach
    void stop() {
        this.threads.shutdownNow();
    }

    private static SavedDataType<Data> type(final String name, final Supplier<Data> constructor, final Runnable parsing) {
        final Codec<Integer> value = Codec.INT.mapResult(new Codec.ResultFunction<>() {
            @Override
            public <T> com.mojang.serialization.DataResult<com.mojang.datafixers.util.Pair<Integer, T>> apply(
                final com.mojang.serialization.DynamicOps<T> ops, final T input,
                final com.mojang.serialization.DataResult<com.mojang.datafixers.util.Pair<Integer, T>> result
            ) {
                parsing.run();
                return result;
            }

            @Override
            public <T> com.mojang.serialization.DataResult<T> coApply(
                final com.mojang.serialization.DynamicOps<T> ops, final Integer input, final com.mojang.serialization.DataResult<T> result
            ) {
                return result;
            }
        });
        return new SavedDataType<>(Identifier.withDefaultNamespace(name), constructor, value.xmap(Data::new, data -> data.value), DataFixTypes.SAVED_DATA_MAP_INDEX);
    }

    private static SavedDataType<Data> type(final String name, final Supplier<Data> constructor) {
        return type(name, constructor, () -> {});
    }

    private static void await(final CyclicBarrier barrier) {
        try {
            barrier.await(20, TimeUnit.SECONDS);
        } catch (final Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("一直等不到");
            }
        } catch (final InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Path file(final String name) {
        return this.directory.resolve("minecraft").resolve(name + ".dat");
    }

    /** 格式正確，內容不是數字。 */
    private byte[] writeBroken(final String name) throws IOException {
        final CompoundTag tag = new CompoundTag();
        tag.putString("data", "broken");
        NbtUtils.addCurrentDataVersion(tag);
        NbtIo.writeCompressed(tag, this.file(name));
        return Files.readAllBytes(this.file(name));
    }

    private int stored(final String name) throws IOException {
        return NbtIo.readCompressed(this.file(name), NbtAccounter.unlimitedHeap()).getIntOr("data", -1);
    }

    private List<Path> backups() throws IOException {
        try (Stream<Path> files = Files.list(this.directory.resolve("minecraft"))) {
            return files.filter(path -> path.getFileName().toString().contains("_unreadable_")).toList();
        }
    }

    @Test
    void constructorMayReadOtherData() {
        final SavedDataType<Data> other = type("other", () -> new Data(2));
        final Data[] inner = new Data[1];
        final Data data = this.storage.computeIfAbsent(type("a", () -> {
            inner[0] = this.storage.computeIfAbsent(other);
            return new Data(1);
        }));
        assertEquals(1, data.value);
        assertSame(inner[0], this.storage.get(other));
    }

    @Test
    void parsingMayReadOtherData() throws IOException {
        this.storage.set(type("a", () -> new Data(0)), new Data(7));
        this.storage.saveAndJoin();
        this.open();
        final SavedDataType<Data> other = type("other", () -> new Data(2));
        final Data data = this.storage.get(type("a", () -> new Data(0), () -> this.storage.computeIfAbsent(other)));
        assertEquals(7, data.value);
        assertNotNull(this.storage.get(other));
    }

    @Test
    void constructorMayCreateTheSameData() {
        final AtomicInteger created = new AtomicInteger();
        final Data[] inner = new Data[1];
        final SavedDataType<Data>[] self = new SavedDataType[1];
        self[0] = type("a", () -> {
            if (created.incrementAndGet() == 1) {
                inner[0] = this.storage.computeIfAbsent(self[0]);
            }
            return new Data(created.get());
        });
        final Data data = this.storage.computeIfAbsent(self[0]);
        assertSame(inner[0], data);
        assertSame(data, this.storage.get(self[0]));
        assertEquals(2, created.get());
    }

    @Test
    void constructorMayLookUpTheSameData() {
        final AtomicInteger created = new AtomicInteger();
        final SavedDataType<Data>[] self = new SavedDataType[1];
        self[0] = type("a", () -> {
            created.incrementAndGet();
            assertNull(this.storage.get(self[0]));
            return new Data(1);
        });
        final Data data = this.storage.computeIfAbsent(self[0]);
        assertSame(data, this.storage.get(self[0]));
        assertEquals(1, created.get());
    }

    @Test
    void simultaneousFirstReadsGetTheSameObject() throws Exception {
        final CyclicBarrier both = new CyclicBarrier(2);
        final SavedDataType<Data> type = type("a", () -> {
            await(both);
            return new Data(1);
        });
        final var first = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        final var second = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        assertSame(first.get(), second.get());
        assertSame(first.get(), this.storage.get(type));
    }

    /** 建構途中等待的事，要靠另一條讀取同一種資料的執行緒才會完成。 */
    @Test
    void otherReadersDoNotWaitForTheConstructor() throws Exception {
        final CountDownLatch constructing = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        final AtomicInteger created = new AtomicInteger();
        final SavedDataType<Data> type = type("a", () -> {
            if (created.incrementAndGet() == 1) {
                constructing.countDown();
                await(finished);
            }
            return new Data(1);
        });
        final var slow = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        await(constructing);
        final Data data = this.storage.computeIfAbsent(type);
        finished.countDown();
        assertSame(data, slow.get());
    }

    @Test
    void brokenFileReadTwiceIsBackedUpOnce() throws Exception {
        final byte[] original = this.writeBroken("a");
        final CyclicBarrier both = new CyclicBarrier(2);
        final SavedDataType<Data> type = type("a", () -> new Data(1), () -> await(both));
        final var first = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        final var second = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        assertSame(first.get(), second.get());
        this.storage.saveAndJoin();
        assertEquals(1, this.stored("a"));
        assertEquals(1, this.backups().size());
        assertArrayEquals(original, Files.readAllBytes(this.backups().getFirst()));
    }

    /** 慢的那條讀到壞檔之後，另一條已經備份並寫入新的內容。 */
    @Test
    void lateReaderKeepsTheNewFile() throws Exception {
        final byte[] original = this.writeBroken("a");
        final CountDownLatch parsing = new CountDownLatch(1);
        final CountDownLatch saved = new CountDownLatch(1);
        final AtomicInteger reads = new AtomicInteger();
        final SavedDataType<Data> type = type("a", () -> new Data(1), () -> {
            if (reads.incrementAndGet() == 1) {
                parsing.countDown();
                await(saved);
            }
        });
        final var late = CompletableFuture.supplyAsync(() -> this.storage.computeIfAbsent(type), this.threads);
        await(parsing);
        final Data data = this.storage.computeIfAbsent(type);
        this.storage.saveAndJoin();
        saved.countDown();
        assertSame(data, late.get());
        assertEquals(1, this.backups().size());
        assertArrayEquals(original, Files.readAllBytes(this.backups().getFirst()));

        data.setDirty();
        this.storage.saveAndJoin();
        assertEquals(1, this.stored("a"));
    }

    /** 載入、寫入又移出快取之後，慢的那條要重新讀取。 */
    @Test
    void lateReaderDoesNotBringBackOldContent() throws Exception {
        this.storage.set(type("a", () -> new Data(0)), new Data(1));
        this.storage.saveAndJoin();
        this.open();
        final CountDownLatch parsing = new CountDownLatch(1);
        final CountDownLatch saved = new CountDownLatch(1);
        final AtomicInteger reads = new AtomicInteger();
        final SavedDataType<Data> type = type("a", () -> new Data(0), () -> {
            if (reads.incrementAndGet() == 1) {
                parsing.countDown();
                await(saved);
            }
        });
        final var late = CompletableFuture.supplyAsync(() -> this.storage.get(type), this.threads);
        await(parsing);
        this.storage.set(type, new Data(1000));
        this.storage.saveAndJoin();
        this.storage.cache.remove(type);
        saved.countDown();
        assertEquals(1000, late.get().value);
    }

    @Test
    void manyThreadsReadingGarbageKeepOneGoodBackup() throws Exception {
        for (int round = 0; round < 150; ++round) {
            final String name = "r" + round;
            final byte[] original = new byte[20_000];
            java.util.Arrays.fill(original, (byte)(round + 1));
            original[0] = 0x1f; // 看起來是 gzip，內容解不開
            original[1] = (byte)0x8b;
            Files.write(this.file(name), original);
            final CyclicBarrier start = new CyclicBarrier(12);
            final SavedDataType<Data> type = type(name, () -> new Data(5));
            final List<CompletableFuture<Data>> all = Stream.generate(() -> CompletableFuture.supplyAsync(() -> {
                await(start);
                final Data data = this.storage.computeIfAbsent(type);
                this.storage.saveAndJoin();
                return data;
            }, this.threads)).limit(12).toList();
            for (final var each : all) {
                assertSame(all.getFirst().get(), each.get());
            }
            final List<Path> kept = this.backups().stream().filter(path -> path.getFileName().toString().startsWith(name + ".dat")).toList();
            assertEquals(1, kept.size(), kept.toString());
            assertArrayEquals(original, Files.readAllBytes(kept.getFirst()));
            assertEquals(5, this.stored(name));
        }
    }
}
