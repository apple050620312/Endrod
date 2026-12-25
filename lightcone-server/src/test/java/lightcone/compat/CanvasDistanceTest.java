package lightcone.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.serialization.Dynamic;
import io.papermc.paper.world.saveddata.PaperLevelOverrides;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lightcone.config.LightConeConfig;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 每個世界的 {@code level_overrides.dat}。CanvasMC 少了 {@code Canvas.Distance} 就整份讀不出來，會重設出生點與難度。 */
class CanvasDistanceTest {

    private static final String KEY = "Canvas.Distance";

    @TempDir
    private Path directory;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void reset() {
        LightConeConfig.load(this.directory.resolve("defaults/lightcone.yml"));
    }

    @Test
    void keepsTheDistances() throws IOException {
        for (final boolean fromCanvas : new boolean[] {true, false}) { // 只有世界資料夾搬過來時沒有 canvas-server.yml
            this.configure(fromCanvas, "");
            assertEquals(world(distance(4)), rewrite(world(distance(4))));
            assertEquals(world(new CompoundTag()), rewrite(world(new CompoundTag())));
        }
    }

    @Test
    void addsTheMissingFieldOnServersFromCanvas() throws IOException {
        this.configure(true, "");
        assertEquals(world(new CompoundTag()), rewrite(world(null)));
        assertEquals(new CompoundTag(), encode(PaperLevelOverrides.createFromRawLevelData(null)).get(KEY));
        this.configure(true, "compat:\n  canvas-config: false\n");
        assertEquals(world(new CompoundTag()), rewrite(world(null)));
    }

    @Test
    void ignoresAnInvalidField() throws IOException {
        for (final Tag invalid : new Tag[] {StringTag.valueOf("far"), IntTag.valueOf(4)}) {
            this.configure(true, "");
            assertEquals(world(new CompoundTag()), rewrite(world(invalid)));
            this.configure(false, "");
            assertEquals(world(null), rewrite(world(invalid)));
        }
    }

    @Test
    void writesTheSameAsFoliaOnOtherServers() throws IOException {
        this.configure(false, "");
        assertEquals(world(null), rewrite(world(null)));
        assertEquals(null, encode(PaperLevelOverrides.createFromRawLevelData(null)).get(KEY));
    }

    @Test
    void canBeTurnedOff() throws IOException {
        this.configure(true, "compat:\n  canvas-data: false\n");
        assertEquals(world(null), rewrite(world(distance(4))));
        assertEquals(world(null), rewrite(world(null)));
    }

    /** 舊版的世界把同一欄放在 {@code level.dat}。 */
    @Test
    void readsTheOldLevelFile() throws IOException {
        this.configure(true, "");
        final CompoundTag level = new CompoundTag();
        level.put(KEY, distance(6));
        assertEquals(distance(6), encode(PaperLevelOverrides.createFromRawLevelData(new Dynamic<>(NbtOps.INSTANCE, level))).get(KEY));
        level.put(KEY, StringTag.valueOf("far"));
        assertEquals(new CompoundTag(), encode(PaperLevelOverrides.createFromRawLevelData(new Dynamic<>(NbtOps.INSTANCE, level))).get(KEY));
    }

    private void configure(final boolean fromCanvas, final String yaml) throws IOException {
        final Path config = Files.createDirectories(this.directory.resolve(fromCanvas ? "canvas" : "other"));
        if (fromCanvas) {
            Files.writeString(config.resolve(CanvasSettings.FILE_NAME), "tile-entity-snapshot-creation: false\n");
        }
        LightConeConfig.load(Files.writeString(config.resolve("lightcone.yml"), yaml));
    }

    /** 讀進來再寫出去，兩次的結果要相同。 */
    private static Tag rewrite(final CompoundTag world) {
        final CompoundTag once = encode(PaperLevelOverrides.CODEC.parse(NbtOps.INSTANCE, world).getOrThrow());
        assertEquals(once, encode(PaperLevelOverrides.CODEC.parse(NbtOps.INSTANCE, once).getOrThrow()));
        return once;
    }

    private static CompoundTag encode(final PaperLevelOverrides overrides) {
        return (CompoundTag)PaperLevelOverrides.CODEC.encodeStart(NbtOps.INSTANCE, overrides).getOrThrow();
    }

    private static CompoundTag world(final Tag distance) {
        final CompoundTag spawn = new CompoundTag();
        spawn.putIntArray("pos", new int[] {300, -60, 300});
        spawn.putFloat("yaw", 90.0F);
        spawn.putFloat("pitch", 0.0F);
        final CompoundTag difficulty = new CompoundTag();
        difficulty.putString("difficulty", "hard");
        difficulty.putBoolean("hardcore", false);
        difficulty.putBoolean("locked", true);
        final CompoundTag ret = new CompoundTag();
        ret.put("spawn", spawn);
        ret.put("difficulty_settings", difficulty);
        ret.putLong("game_time", 14501L);
        ret.putBoolean("initialized", true);
        ret.putInt("game_type", 1);
        if (distance != null) {
            ret.put(KEY, distance);
        }
        return ret;
    }

    private static CompoundTag distance(final int view) {
        final CompoundTag ret = new CompoundTag();
        ret.putInt("ViewDistance", view);
        ret.putInt("SimulationDistance", 3);
        return ret;
    }
}
