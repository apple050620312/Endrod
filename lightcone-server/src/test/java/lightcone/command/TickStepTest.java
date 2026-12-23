package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.concurrentutil.map.SWMRLong2ObjectHashTable;
import io.papermc.paper.threadedregions.RegionizedData;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 各區域各自計算凍結期間的步數，全域先走完時較慢的區域還有剩餘。世界與區域只有用到的欄位。 */
class TickStepTest {

    private static Unsafe unsafe;
    private final RegionizedWorldData[] regions = new RegionizedWorldData[2];
    private ServerTickRateManager manager;

    @BeforeAll
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T shell(final Class<T> type) throws InstantiationException {
        return (T)unsafe.allocateInstance(type);
    }

    private static void set(final Class<?> owner, final Object target, final String name, final Object value) throws NoSuchFieldException {
        unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
    }

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void world() throws ReflectiveOperationException {
        final ServerLevel level = shell(ServerLevel.class);
        final RegionizedData<RegionizedWorldData> key = shell(RegionizedData.class);
        set(Level.class, level, "worldRegionData", key);
        final ThreadedRegionizer regioniser = shell(ThreadedRegionizer.class);
        set(ServerLevel.class, level, "regioniser", regioniser);
        final SWMRLong2ObjectHashTable<ThreadedRegion> byId = new SWMRLong2ObjectHashTable<>();
        set(ThreadedRegionizer.class, regioniser, "regionsById", byId);
        for (int i = 0; i < this.regions.length; ++i) {
            this.regions[i] = shell(RegionizedWorldData.class);
            final TickRegionData data = shell(TickRegionData.class);
            final Reference2ReferenceOpenHashMap<Object, Object> values = new Reference2ReferenceOpenHashMap<>();
            values.put(key, this.regions[i]);
            set(TickRegionData.class, data, "regionizedData", values);
            set(TickRegionData.class, data, "world", level);
            final ThreadedRegion region = shell(ThreadedRegion.class);
            set(ThreadedRegion.class, region, "data", data);
            byId.put(i + 1, region);
        }
        final DedicatedPlayerList players = shell(DedicatedPlayerList.class);
        set(PlayerList.class, players, "players", new CopyOnWriteArrayList<>());
        final DedicatedServer server = shell(DedicatedServer.class);
        set(MinecraftServer.class, server, "levels", Map.of(Level.OVERWORLD, level));
        set(MinecraftServer.class, server, "playerList", players);
        this.manager = new ServerTickRateManager(server);
        this.manager.setFrozen(true);
    }

    @Test
    void 全域走完之後仍然可以停止較慢的區域() {
        assertTrue(this.manager.stepGameIfPaused(3));
        for (int i = 0; i < 3; ++i) {
            this.manager.tick();
        }
        this.regions[0].lightcone$steps = 0;
        assertEquals(3, this.regions[1].lightcone$steps);
        assertTrue(this.manager.isSteppingForward());
        assertTrue(this.manager.stopStepping());
        assertEquals(0, this.regions[1].lightcone$steps);
    }

    @Test
    void 全部走完之後沒有東西可以停止() {
        this.manager.stepGameIfPaused(1);
        this.manager.tick();
        this.regions[0].lightcone$steps = 0;
        this.regions[1].lightcone$steps = 0;
        assertFalse(this.manager.isSteppingForward());
        assertFalse(this.manager.stopStepping());
    }

    @Test
    void 走到一半停止時各區域都停止() {
        this.manager.stepGameIfPaused(5);
        assertTrue(this.manager.stopStepping());
        assertEquals(0, this.regions[0].lightcone$steps);
        assertEquals(0, this.regions[1].lightcone$steps);
        assertFalse(this.manager.stopStepping());
    }
}
