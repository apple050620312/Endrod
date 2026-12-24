package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.bukkit.craftbukkit.entity.HandleProbe;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 外掛取得內部物件時，只有自己的執行緒可以略過擁有權檢查。 */
class AsyncReadsTest {

    /** 由外掛的載入器重新載入，堆疊上才是外掛的類別。 */
    public static final class GetsHandle implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.getHandle();
        }
    }

    public static final class SetsVelocity implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.setVelocity();
        }
    }

    /** 只把封包送給玩家，不改世界。 */
    public static final class SendsPackets implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.sendEquipmentChange() && HandleProbe.sendPotionEffectChange() && HandleProbe.sendPotionEffectChangeRemove()
                && HandleProbe.sendEntityEffect() && HandleProbe.sendBlockDamage() && HandleProbe.playHurtAnimation() && HandleProbe.playEffect();
        }
    }

    /** 送封包之外還會改實體的揮手狀態。 */
    public static final class SwingsHand implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.swingMainHand();
        }
    }

    private static final class PluginLoader extends ClassLoader implements ConfiguredPluginClassLoader {
        private final PluginMeta meta;

        PluginLoader(final String name) {
            super(AsyncReadsTest.class.getClassLoader());
            this.meta = new PluginDescriptionFile(name, "1", "example.Main");
        }

        @SuppressWarnings("unchecked")
        Callable<Boolean> load(final Class<?> type) throws Exception {
            try (InputStream in = AsyncReadsTest.class.getResourceAsStream("AsyncReadsTest$" + type.getSimpleName() + ".class")) {
                final byte[] code = in.readAllBytes();
                return (Callable<Boolean>)this.defineClass(type.getName(), code, 0, code.length).getDeclaredConstructor().newInstance();
            }
        }

        @Override
        public PluginMeta getConfiguration() {
            return this.meta;
        }

        @Override
        public Class<?> loadClass(final String name, final boolean resolve, final boolean checkGlobal, final boolean checkLibraries) throws ClassNotFoundException {
            return this.loadClass(name, resolve);
        }

        @Override
        public void init(final JavaPlugin plugin) {}

        @Override
        public JavaPlugin getPlugin() {
            return null;
        }

        @Override
        public PluginClassLoaderGroup getGroup() {
            return null;
        }

        @Override
        public void close() {}
    }

    private boolean active;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @SuppressWarnings("unchecked")
    private static Set<String> queued() throws Exception {
        return (Set<String>)field("QUEUED").get(null);
    }

    private static Field field(final String name) throws Exception {
        final Field field = PluginTiers.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @BeforeEach
    void start() throws Exception {
        this.active = field("active").getBoolean(null);
        field("active").setBoolean(null, true);
        queued().add("AsyncQueued");
    }

    @AfterEach
    void stop() throws Exception {
        queued().remove("AsyncQueued");
        field("active").setBoolean(null, this.active);
    }

    private static boolean onOwnThread(final Callable<Boolean> call) throws Exception {
        final FutureTask<Boolean> task = new FutureTask<>(call);
        new Thread(task, "plugin network").start();
        return task.get();
    }

    private static boolean onRegionThread(final Callable<Boolean> call) throws Exception {
        final FutureTask<Boolean> task = new FutureTask<>(call);
        new TickThread(task, "region").start();
        return task.get();
    }

    @Test
    void queuedPluginGetsHandleOnItsOwnThread() throws Exception {
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(GetsHandle.class)));
    }

    /** 區域執行緒碰到別的區域的實體時要取得獨占，不可以在這裡放行。 */
    @Test
    void regionThreadNeverSkipsTheCheck() throws Exception {
        assertFalse(onRegionThread(new PluginLoader("AsyncQueued").load(GetsHandle.class)));
    }

    @Test
    void pluginThatSupportsRegionsIsStillChecked() throws Exception {
        assertFalse(onOwnThread(new PluginLoader("AsyncNative").load(GetsHandle.class)));
        assertFalse(onOwnThread(new GetsHandle()));
    }

    /** 其他方法內部也用 getHandle，外掛直接呼叫的不是它就不放行。 */
    @Test
    void methodsThatUseTheHandleAreStillChecked() throws Exception {
        assertFalse(onOwnThread(new PluginLoader("AsyncQueued").load(SetsVelocity.class)));
    }

    @Test
    void queuedPluginSendsPacketsAboutEntitiesOnItsOwnThread() throws Exception {
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(SendsPackets.class)));
        assertFalse(onOwnThread(new PluginLoader("AsyncNative").load(SendsPackets.class)));
        assertFalse(onRegionThread(new PluginLoader("AsyncQueued").load(SendsPackets.class)));
        assertFalse(onOwnThread(new PluginLoader("AsyncQueued").load(SwingsHand.class)));
    }
}
