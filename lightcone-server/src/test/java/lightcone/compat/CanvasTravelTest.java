package lightcone.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lightcone.config.LightConeConfig;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

/** 傳送之前先放棄走路的路線，只在從 CanvasMC 換過來時照做。 */
class CanvasTravelTest {

    private static Unsafe unsafe;

    @TempDir
    private Path directory;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    @AfterEach
    void stop() throws IOException {
        LightConeConfig.load(Files.writeString(Files.createDirectories(this.directory.resolve("after")).resolve("lightcone.yml"), ""));
    }

    @Test
    void 從CanvasMC換過來時先放棄路線() throws Exception {
        assertEquals(List.of(false, true), List.of(this.keepsPath(true), this.keepsPath(false)));
    }

    private boolean keepsPath(final boolean fromCanvas) throws Exception {
        final Path config = Files.createDirectories(this.directory.resolve(fromCanvas ? "canvas" : "other"));
        if (fromCanvas) {
            Files.writeString(config.resolve(CanvasSettings.FILE_NAME), "tile-entity-snapshot-creation: false\n");
        }
        LightConeConfig.load(Files.writeString(config.resolve("lightcone.yml"), "travel:\n  keep-open-screens: true\n")); // 這裡只看路線
        final Mob mob = (Mob)unsafe.allocateInstance(Zombie.class);
        final PathNavigation navigation = (PathNavigation)unsafe.allocateInstance(GroundPathNavigation.class);
        set(Mob.class, "navigation", mob, navigation);
        set(PathNavigation.class, "path", navigation, new net.minecraft.world.level.pathfinder.Path(List.of(), BlockPos.ZERO, true));
        assertTrue(CanvasTravel.prepare(mob));
        return navigation.getPath() != null;
    }

    /** CanvasMC 的區域比較大，附近的傳送在它那裡沒有離開區域，不會顯示載入畫面。 */
    @Test
    void 傳到附近或伺服器端開著畫面時不顯示載入畫面() throws Exception {
        final Path config = Files.createDirectories(this.directory.resolve("loading"));
        Files.writeString(config.resolve(CanvasSettings.FILE_NAME), "server-mod-name: Canvas\n");
        LightConeConfig.load(Files.writeString(config.resolve("lightcone.yml"), ""));
        final ServerPlayer player = (ServerPlayer)unsafe.allocateInstance(ServerPlayer.class);
        assertFalse(CanvasTravel.needsLoading(player), "沒有連線");
        player.connection = (ServerGamePacketListenerImpl)unsafe.allocateInstance(ServerGamePacketListenerImpl.class);
        assertTrue(CanvasTravel.needsLoading(player));
        player.lightcone$nearby = true;
        assertFalse(CanvasTravel.needsLoading(player));
        player.lightcone$nearby = false;
        player.containerMenu = (AbstractContainerMenu)unsafe.allocateInstance(ChestMenu.class);
        assertFalse(CanvasTravel.needsLoading(player));
        player.containerMenu = null;
        LightConeConfig.load(Files.writeString(config.resolve("lightcone.yml"), "travel:\n  loading-screen: false\n"));
        assertFalse(CanvasTravel.needsLoading(player));
    }

    private static void set(final Class<?> type, final String name, final Object target, final Object value) throws Exception {
        unsafe.putObject(target, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }
}
