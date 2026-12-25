package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lightcone.config.LightConeConfig;
import lightcone.world.CanvasPearls.Login;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.PlayerDataStorage;
import net.minecraft.world.level.storage.SavedDataStorage;
import net.minecraft.world.level.storage.ValueOutput;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

/** 讀取 CanvasMC 存的終界珍珠。每個測試都透過檔案進出，內容和伺服器實際寫出的相同。 */
class CanvasPearlsTest {

    private static final UUID PLAYER = new UUID(1, 1);
    private static final UUID OTHER = new UUID(1, 2);
    private static final UUID FIRST = new UUID(2, 1);
    private static final UUID SECOND = new UUID(2, 2);

    @TempDir
    private Path directory;
    private SavedDataStorage storage;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void createPlayerDirectory() throws IOException {
        Files.createDirectories(this.playerFile().getParent());
    }

    @AfterEach
    void reset() throws IOException {
        this.awaitWrites();
        LightConeConfig.load(this.directory.resolve("defaults.yml"));
        Files.deleteIfExists(this.file());
        this.start();
    }

    @Test
    void doesNothingWithoutTheFile() {
        this.start();
        final CompoundTag player = player(false, ours(FIRST));
        final CompoundTag before = player.copy();
        assertSame(player, restore(PLAYER, player));
        CanvasPearls.saving(player(Login.WITH_LIST, PLAYER), player, Optional::empty);
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        assertEquals(before, player);
        this.flush();
        assertFalse(Files.exists(this.file().getParent()));
    }

    @Test
    void canBeTurnedOff() throws IOException {
        LightConeConfig.load(Files.writeString(this.directory.resolve("lightcone.yml"), "compat:\n  canvas-data: false\n"));
        this.write(PLAYER, theirs(FIRST));
        final byte[] file = Files.readAllBytes(this.file());
        this.start();
        final CompoundTag player = player(false);
        assertSame(player, restore(PLAYER, player));
        CanvasPearls.saving(player(Login.WITH_LIST, PLAYER), player, Optional::empty);
        assertEquals(player(false), player);
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        this.flush();
        assertArrayEquals(file, Files.readAllBytes(this.file()));
    }

    @Test
    void doesNotDependOnTheCanvasSettings() throws IOException {
        LightConeConfig.load(Files.writeString(this.directory.resolve("lightcone.yml"), "compat:\n  canvas-config: false\n"));
        this.write(PLAYER, theirs(FIRST));
        this.start();
        assertEquals(List.of(ours(FIRST)), pearls(restore(PLAYER, player(false))));
    }

    @Test
    void takesPearlsFromCanvasWhenItSavedThePlayerLast() throws IOException {
        this.write(PLAYER, theirs(FIRST), theirs(SECOND));
        this.start();
        assertEquals(List.of(ours(FIRST), ours(SECOND)), pearls(restore(PLAYER, player(false))));
        final CompoundTag other = player(false);
        assertSame(other, restore(OTHER, other));
    }

    /** 在這裡用掉珍珠之後，清單可能還沒寫進硬碟就當機。 */
    @Test
    void ignoresTheListWhenWeSavedThePlayerLast() throws IOException {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        assertEquals(List.of(), pearls(restore(PLAYER, player(true))));
        assertEquals(List.of(ours(SECOND)), pearls(restore(PLAYER, player(true, ours(SECOND)))));
    }

    @Test
    void keepsOnePearlWhenBothHaveIt() throws IOException {
        this.write(PLAYER, theirs(FIRST), theirs(SECOND));
        this.start();
        final CompoundTag moved = ours(FIRST);
        moved.putString("where", "玩家存檔");
        assertEquals(List.of(moved, ours(SECOND)), pearls(restore(PLAYER, player(false, moved))));
    }

    /** 登入之後、第一次存檔之前當機或斷線時，珍珠還在清單裡。 */
    @Test
    void keepsTheListUntilThePlayerIsSaved() throws IOException {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        assertEquals(List.of(ours(FIRST)), pearls(restore(PLAYER, player(false))));
        this.flush();
        assertEquals(List.of(theirs(FIRST)), this.read(PLAYER));
        this.start();
        assertEquals(List.of(ours(FIRST)), pearls(restore(PLAYER, player(false))));

        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        this.flush();
        assertEquals(List.of(), this.read(PLAYER));
    }

    /** 不寫玩家存檔時沒有別的地方可以放，珍珠要留在清單裡。 */
    @Test
    void leavesTheListAloneWhenPlayersAreNotSaved() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        final byte[] file = Files.readAllBytes(this.file());
        this.start();
        org.spigotmc.SpigotConfig.disablePlayerDataSaving = true;
        try {
            final CompoundTag player = player(false);
            for (int login = 0; login < 2; ++login) {
                assertSame(player, restore(PLAYER, player));
                this.save(Login.WITH_LIST, player);
            }
        } finally {
            org.spigotmc.SpigotConfig.disablePlayerDataSaving = false;
        }
        this.flush();
        assertArrayEquals(file, Files.readAllBytes(this.file()));
        assertFalse(Files.exists(this.playerFile()));
    }

    /** 玩家存檔不見了，或之前沒有開啟存檔。登入時不會讀存檔，也就沒有看過清單。 */
    @Test
    void loginWithoutAPlayerFileKeepsTheList() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        this.saveTwiceWithoutTheList(player(Login.WITHOUT_LIST, PLAYER));
    }

    /** 重新載入設定時關掉 disable-saving，登入時略過的珍珠還沒有還原。 */
    @Test
    void turningSavingOnLaterKeepsTheList() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        final SavedPlayer player = player(Login.WITHOUT_LIST, PLAYER);
        org.spigotmc.SpigotConfig.disablePlayerDataSaving = true;
        try {
            CanvasPearls.restore(player, player(false));
        } finally {
            org.spigotmc.SpigotConfig.disablePlayerDataSaving = false;
        }
        this.saveTwiceWithoutTheList(player);
    }

    private void saveTwiceWithoutTheList(final SavedPlayer player) throws Exception {
        for (int save = 0; save < 2; ++save) {
            this.save(player, player(false, ours(SECOND)));
            this.flush();
            assertEquals(List.of(theirs(FIRST)), this.read(PLAYER));
            assertEquals(player(false, ours(SECOND)), this.stored());
        }

        final SavedPlayer next = player(Login.WITHOUT_LIST, PLAYER);
        final CompoundTag restored = CanvasPearls.restore(next, this.stored());
        assertEquals(List.of(ours(SECOND), ours(FIRST)), pearls(restored));
        this.save(next, restored);
        this.flush();
        assertEquals(List.of(), this.read(PLAYER));
        assertTrue(this.stored().contains(CanvasPearls.MARKER));
    }

    /** 外掛自己建立玩家物件來改離線資料，清單裡的珍珠還沒有人讀進來。 */
    @Test
    void offlineSaveKeepsTheList() throws Exception {
        for (final boolean known : new boolean[] {true, false}) {
            Files.deleteIfExists(this.playerFile());
            if (known) {
                this.store(player(false));
            }
            this.write(PLAYER, theirs(FIRST));
            this.start();
            this.save(Login.NONE, player(false));
            this.flush();
            assertFalse(this.stored().contains(CanvasPearls.MARKER));
            assertEquals(List.of(theirs(FIRST)), this.read(PLAYER));
            assertEquals(List.of(ours(FIRST)), pearls(restore(PLAYER, this.stored())));
        }
    }

    /** 標記不見的話，清單裡已經用掉的珍珠會再出現。 */
    @Test
    void offlineSaveKeepsTheMarker() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        this.store(player(true));
        this.start();
        this.save(Login.NONE, player(false));
        this.flush();
        assertTrue(this.stored().contains(CanvasPearls.MARKER));
        assertEquals(List.of(theirs(FIRST)), this.read(PLAYER));
        assertEquals(List.of(), pearls(restore(PLAYER, this.stored())));
    }

    @Test
    void offlineSaveKeepsStoredPearls() throws Exception {
        this.write(OTHER, theirs(SECOND));
        this.store(player(true, ours(FIRST)));
        this.start();
        this.save(Login.NONE, player(false));
        assertEquals(List.of(ours(FIRST)), pearls(this.stored()));
        this.save(Login.NONE, player(false, ours(SECOND)));
        assertEquals(List.of(ours(SECOND)), pearls(this.stored()));
    }

    @Test
    void offlineSaveSurvivesUnreadablePlayerFiles() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        Files.write(this.playerFile(), new byte[] {1, 2, 3});
        this.save(Login.NONE, player(false, ours(SECOND)));
        assertEquals(List.of(ours(SECOND)), pearls(this.stored()));

        // 主檔壞掉時，外掛讀到的是上一次的存檔
        this.store(player(true, ours(FIRST)));
        Files.move(this.playerFile(), this.playerFile().resolveSibling(PLAYER + ".dat_old"), StandardCopyOption.REPLACE_EXISTING);
        Files.write(this.playerFile(), new byte[] {1, 2, 3});
        this.save(Login.NONE, player(false));
        assertTrue(this.stored().contains(CanvasPearls.MARKER));
        assertEquals(List.of(ours(FIRST)), pearls(this.stored()));
    }

    /** 沒有 CanvasMC 的檔案時，存檔的內容和 Folia 相同。 */
    @Test
    void savesPlayersUnchangedWithoutTheFile() throws Exception {
        this.start();
        for (final Login login : Login.values()) {
            this.store(player(true, ours(FIRST)));
            this.save(login, player(false));
            assertEquals(player(false), this.stored());
        }
    }

    /** 新玩家第一次存檔之後就有檔案了，之後仍然以現在的珍珠為準。 */
    @Test
    void newPlayerKeepsOnlyCurrentPearls() throws Exception {
        this.write(OTHER, theirs(SECOND));
        this.start();
        this.save(Login.WITH_LIST, player(false, ours(FIRST)));
        assertEquals(List.of(ours(FIRST)), pearls(this.stored()));
        this.save(Login.WITH_LIST, player(false));
        assertEquals(List.of(), pearls(this.stored()));
        assertTrue(this.stored().contains(CanvasPearls.MARKER));
    }

    /** 等到下一次自動存檔才寫的話，中間當機又換回 CanvasMC，用掉的珍珠會再出現。 */
    @Test
    void updatesTheFileRightAfterThePlayerIsSaved() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        this.start();
        this.save(Login.WITH_LIST, player(false));
        this.awaitWrites();
        assertEquals(List.of(), this.read(PLAYER));
    }

    /** 不同區域的玩家同時存檔時，修改、編碼與排入寫入要在同一把鎖裡，較舊的內容才不會晚寫。 */
    @Test
    void holdsTheLockUntilTheWriteIsQueued() throws Exception {
        this.write(PLAYER, theirs(FIRST));
        final List<Boolean> held = new ArrayList<>();
        this.storage = new SavedDataStorage(this.directory, DataFixers.getDataFixer(), HolderLookup.Provider.create(Stream.empty())) {
            @Override
            public void lightcone$saveNow(final SavedDataType<?> type, final SavedData data) {
                held.add(Thread.holdsLock(data));
                super.lightcone$saveNow(type, data);
            }
        };
        CanvasPearls.load(this.storage);
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        assertEquals(List.of(true), held);
    }

    @Test
    void savingOnePlayerKeepsTheOthers() throws IOException {
        this.write(PLAYER, theirs(FIRST));
        final CompoundTag root = this.root();
        root.getCompoundOrEmpty("data").getCompoundOrEmpty("Data").put(OTHER.toString(), list(theirs(SECOND)));
        NbtIo.writeCompressed(root, this.file());
        this.start();
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        this.flush();
        assertFalse(this.data().contains(PLAYER.toString()));
        assertEquals(List.of(theirs(SECOND)), this.read(OTHER));
    }

    @Test
    void keepsWhatItCannotRead() throws IOException {
        final CompoundTag noLevel = theirs(FIRST);
        noLevel.remove("level");
        final CompoundTag noData = theirs(FIRST);
        noData.remove("data");
        final CompoundTag badLevel = theirs(FIRST);
        badLevel.putString("level", "Not A World");
        final CompoundTag notAPearl = theirs(FIRST);
        notAPearl.getCompoundOrEmpty("data").putString("id", "minecraft:pig");
        final Tag[] damaged = {noLevel, noData, badLevel, notAPearl, StringTag.valueOf("?")};
        this.write(PLAYER, Stream.concat(Stream.of(damaged), Stream.of(theirs(SECOND))).toArray(Tag[]::new));
        final CompoundTag root = this.root();
        root.getCompoundOrEmpty("data").putString("extra", "kept");
        root.getCompoundOrEmpty("data").getCompoundOrEmpty("Data").putString("not a player", "kept");
        root.getCompoundOrEmpty("data").getCompoundOrEmpty("Data").putString(OTHER.toString(), "kept");
        NbtIo.writeCompressed(root, this.file());
        this.start();

        assertEquals(List.of(ours(SECOND)), pearls(restore(PLAYER, player(false))));
        assertEquals(List.of(), pearls(restore(OTHER, player(false))));
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        CanvasPearls.saved(player(Login.WITH_LIST, OTHER));
        this.flush();
        assertEquals(List.of(damaged), this.read(PLAYER));
        assertEquals("kept", this.root().getCompoundOrEmpty("data").getStringOr("extra", ""));
        assertEquals("kept", this.data().getStringOr("not a player", ""));
        assertEquals("kept", this.data().getStringOr(OTHER.toString(), ""));
    }

    @Test
    void startsWithoutTheListWhenTheFileIsDamaged() throws IOException {
        Files.createDirectories(this.file().getParent());
        for (final byte[] damaged : new byte[][] {{}, {1, 2, 3}, {31, (byte) 139, 0}}) {
            Files.write(this.file(), damaged);
            this.start();
            final CompoundTag player = player(false, ours(FIRST));
            assertSame(player, restore(PLAYER, player));
            CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
            this.flush();
            assertArrayEquals(damaged, Files.readAllBytes(this.file()));
        }
    }

    @Test
    void doesNotRewriteAnUnchangedFile() throws IOException {
        this.write(OTHER, theirs(SECOND));
        this.start();
        final var before = Files.getLastModifiedTime(this.file());
        CanvasPearls.saved(player(Login.WITH_LIST, PLAYER));
        assertTrue(this.storage.scheduleSave().isDone());
        assertEquals(before, Files.getLastModifiedTime(this.file()));
    }

    /** 重新開檔，和重新啟動伺服器一樣。 */
    private void start() {
        this.storage = new SavedDataStorage(this.directory, DataFixers.getDataFixer(), HolderLookup.Provider.create(Stream.empty()));
        CanvasPearls.load(this.storage);
    }

    private void flush() {
        this.storage.saveAndJoin();
        this.awaitWrites();
    }

    private void awaitWrites() {
        final long deadline = System.nanoTime() + 10_000_000_000L;
        while (this.storage != null && this.storage.hasPendingWrites()) {
            assertTrue(System.nanoTime() < deadline);
            Thread.onSpinWait();
        }
    }

    /** 內容固定的玩家。 */
    private static final class SavedPlayer extends ServerPlayer {

        private CompoundTag content;

        private SavedPlayer() {
            super(null, null, null, null);
        }

        @Override
        public void saveWithoutId(final ValueOutput output) {
            this.content.forEach((key, value) -> output.store(key, ExtraCodecs.NBT, value));
        }

        @Override
        public RegistryAccess registryAccess() {
            return RegistryAccess.EMPTY;
        }

        @Override
        public String getPlainTextName() {
            return "player";
        }
    }

    private static Unsafe unsafe() {
        try {
            final Field field = Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (Unsafe)field.get(null);
        } catch (final ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static SavedPlayer player(final Login login, final UUID id) {
        try {
            final SavedPlayer ret = (SavedPlayer)unsafe().allocateInstance(SavedPlayer.class);
            ret.setUUID(id);
            ret.lightcone$pearlList = login;
            return ret;
        } catch (final InstantiationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static CompoundTag restore(final UUID id, final CompoundTag data) {
        return CanvasPearls.restore(player(Login.WITHOUT_LIST, id), data);
    }

    private void save(final Login login, final CompoundTag content) throws ReflectiveOperationException {
        this.save(player(login, PLAYER), content);
    }

    /** 透過真正的 {@link PlayerDataStorage} 存檔。 */
    private void save(final SavedPlayer player, final CompoundTag content) throws ReflectiveOperationException {
        final PlayerDataStorage files = (PlayerDataStorage)unsafe().allocateInstance(PlayerDataStorage.class);
        unsafe().putObject(files, unsafe().objectFieldOffset(PlayerDataStorage.class.getDeclaredField("playerDir")), this.playerFile().getParent().toFile());
        player.content = content;
        assertTrue(files.lightcone$save(player));
    }

    private Path playerFile() {
        return this.directory.resolve("players").resolve(PLAYER + ".dat");
    }

    private void store(final CompoundTag content) throws IOException {
        NbtIo.writeCompressed(content, this.playerFile());
    }

    private CompoundTag stored() throws IOException {
        return NbtIo.readCompressed(this.playerFile(), NbtAccounter.unlimitedHeap());
    }

    private Path file() {
        return this.directory.resolve("canvas/pearls.dat");
    }

    private void write(final UUID player, final Tag... pearls) throws IOException {
        final CompoundTag players = new CompoundTag();
        players.put(player.toString(), list(pearls));
        final CompoundTag data = new CompoundTag();
        data.put("Data", players);
        final CompoundTag root = new CompoundTag();
        root.put("data", data);
        NbtUtils.addCurrentDataVersion(root);
        Files.createDirectories(this.file().getParent());
        NbtIo.writeCompressed(root, this.file());
    }

    private CompoundTag root() throws IOException {
        return NbtIo.readCompressed(this.file(), NbtAccounter.unlimitedHeap());
    }

    private CompoundTag data() throws IOException {
        return this.root().getCompoundOrEmpty("data").getCompoundOrEmpty("Data");
    }

    private List<Tag> read(final UUID player) throws IOException {
        return List.copyOf(this.data().getListOrEmpty(player.toString()));
    }

    private static CompoundTag player(final boolean marked, final CompoundTag... pearls) {
        final CompoundTag ret = new CompoundTag();
        ret.putString("Dimension", "minecraft:overworld");
        NbtUtils.addCurrentDataVersion(ret);
        if (pearls.length != 0) {
            ret.put("ender_pearls", list(pearls));
        }
        if (marked) {
            ret.putBoolean(CanvasPearls.MARKER, true);
        }
        return ret;
    }

    private static List<Tag> pearls(final CompoundTag player) {
        return List.copyOf(player.getListOrEmpty("ender_pearls"));
    }

    private static CompoundTag ours(final UUID id) {
        final CompoundTag ret = entity(id);
        ret.putString("ender_pearl_dimension", "minecraft:the_nether");
        return ret;
    }

    private static CompoundTag theirs(final UUID id) {
        final CompoundTag ret = new CompoundTag();
        ret.putString("uuid", id.toString());
        ret.putString("level", "minecraft:the_nether");
        ret.put("data", entity(id));
        return ret;
    }

    private static CompoundTag entity(final UUID id) {
        final CompoundTag ret = new CompoundTag();
        ret.putString("id", "minecraft:ender_pearl");
        ret.store("UUID", UUIDUtil.CODEC, id);
        ret.putDouble("fall_distance", 1.5);
        return ret;
    }

    private static ListTag list(final Tag... tags) {
        final ListTag ret = new ListTag();
        ret.addAll(List.of(tags));
        return ret;
    }
}
