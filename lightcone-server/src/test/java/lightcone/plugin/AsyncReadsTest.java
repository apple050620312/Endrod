package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import lightcone.config.LightConeConfig;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.bukkit.craftbukkit.entity.HandleProbe;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 排隊的外掛在自己的執行緒上可以略過哪些擁有權檢查。 */
class AsyncReadsTest {

    /** 由外掛的載入器重新載入，堆疊上才是外掛的類別。 */
    public static final class GetsHandle implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.getHandle();
        }
    }

    /** 取得實體的方法檢查擁有權時問的。 */
    public static final class EntersEntity implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return AsyncReads.isAllowed("Accessing entity state off owning region's thread");
        }
    }

    public static final class SetsHealth implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.setHealth();
        }
    }

    public static final class Teleports implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.teleport();
        }
    }

    public static final class Kicks implements Callable<Boolean> {
        @Override
        public Boolean call() {
            return HandleProbe.kick();
        }
    }

    /** 執行時堆疊上沒有外掛自己的方法，只有方法參照產生的類別。 */
    public static final class PassesMethodReference implements Supplier<Callable<Boolean>> {
        @Override
        public Callable<Boolean> get() {
            return HandleProbe::getHandle;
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

    /** 送封包之外還會改實體的揮手狀態。Paper 也不檢查。 */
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
        <T> T load(final Class<?> type) throws Exception {
            try (InputStream in = AsyncReadsTest.class.getResourceAsStream("AsyncReadsTest$" + type.getSimpleName() + ".class")) {
                final byte[] code = in.readAllBytes();
                return (T)this.defineClass(type.getName(), code, 0, code.length).getDeclaredConstructor().newInstance();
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

    @TempDir
    private Path dir;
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
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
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

    /** Paper 不檢查這些寫入。 */
    @Test
    void queuedPluginWritesToTheEntity() throws Exception {
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(SetsHealth.class)));
        assertFalse(onOwnThread(new PluginLoader("AsyncNative").load(SetsHealth.class)));
    }

    /** 傳送與移除實體等檢查沒有列出來，不可以因為外掛排隊就放行。 */
    @Test
    void checksThatAreNotListedStillFail() throws Exception {
        assertFalse(onOwnThread(new PluginLoader("AsyncQueued").load(Teleports.class)));
    }

    @Test
    void methodReferenceRunByAnotherThreadBelongsToThePlugin() throws Exception {
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").<Supplier<Callable<Boolean>>>load(PassesMethodReference.class).get()));
        assertFalse(onOwnThread(new PluginLoader("AsyncNative").<Supplier<Callable<Boolean>>>load(PassesMethodReference.class).get()));
    }

    /** 確認過之後的幾次不再走訪堆疊，用完要重新確認。執行緒池換成別的外掛的工作時，最多多放行這幾次。 */
    @Test
    void confirmedThreadIsCheckedAgainAfterAWhile() throws Exception {
        final Callable<Boolean> queued = new PluginLoader("AsyncQueued").load(GetsHandle.class);
        final Callable<Boolean> supported = new PluginLoader("AsyncNative").load(GetsHandle.class);
        assertTrue(onOwnThread(() -> {
            assertFalse(AsyncReads.isConfirmed());
            assertTrue(queued.call());
            assertFalse(supported.call()); // 每次都看是哪個方法要求檢查的入口，不受影響
            for (int left = AsyncReads.TRUSTED_CALLS; left > 0; --left) {
                assertTrue(AsyncReads.isConfirmed());
            }
            assertFalse(AsyncReads.isConfirmed());
            return queued.call() && AsyncReads.isConfirmed();
        }));
    }

    /** 取得實體之後什麼都能做，所以每次都確認呼叫者：執行緒剛執行過排隊的外掛，也不可以放行接著執行的其他外掛。 */
    @Test
    void confirmedThreadStillChecksWhoGetsTheEntity() throws Exception {
        final Callable<Boolean> queued = new PluginLoader("AsyncQueued").load(EntersEntity.class);
        final Callable<Boolean> blocks = new PluginLoader("AsyncQueued").load(GetsHandle.class);
        final Callable<Boolean> supported = new PluginLoader("AsyncNative").load(EntersEntity.class);
        assertTrue(onOwnThread(() -> {
            assertTrue(blocks.call());
            assertFalse(supported.call());
            assertTrue(queued.call());
            assertFalse(supported.call());
            return AsyncReads.isConfirmed(); // 方塊與世界的讀寫仍然只確認一次
        }));
    }

    /** 拒絕操作時每次都確認呼叫者，同一條執行緒上伺服器自己的工作不可以被當成外掛的。 */
    @Test
    void confirmedThreadDoesNotRefuseWorkOfTheServer() throws Exception {
        final Callable<Boolean> queued = new PluginLoader("AsyncQueued").load(GetsHandle.class);
        assertTrue(onOwnThread(() -> queued.call() && new Kicks().call()));
        assertFalse(onOwnThread(() -> queued.call() && AsyncReads.isQueuedCaller()));
        assertFalse(onRegionThread(() -> queued.call() || AsyncReads.isConfirmed()));
    }

    @Test
    void everythingIsRefusedWhenTurnedOff() throws Exception {
        LightConeConfig.load(Files.writeString(this.dir.resolve("off.yml"), "plugins:\n  async-access: false\n"));
        assertFalse(onOwnThread(new PluginLoader("AsyncQueued").load(GetsHandle.class)));
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(Kicks.class)));
    }

    /** Paper 不允許在背景踢出玩家；標示支援的外掛照 Folia 的規則可以。 */
    @Test
    void operationsPaperRefusesAreRefusedForQueuedPlugins() throws Exception {
        final Callable<Boolean> queued = new PluginLoader("AsyncQueued").load(Kicks.class);
        assertThrows(ExecutionException.class, () -> onOwnThread(queued));
        assertTrue(onRegionThread(queued));
        assertTrue(onOwnThread(new PluginLoader("AsyncNative").load(Kicks.class)));
    }

    @Test
    void queuedPluginSendsPacketsAboutEntitiesOnItsOwnThread() throws Exception {
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(SendsPackets.class)));
        assertFalse(onOwnThread(new PluginLoader("AsyncNative").load(SendsPackets.class)));
        assertFalse(onRegionThread(new PluginLoader("AsyncQueued").load(SendsPackets.class)));
        assertTrue(onOwnThread(new PluginLoader("AsyncQueued").load(SwingsHand.class)));
    }

    /** 只有原版指令時，協調器也是啟用的。產生地形等其他執行緒不可以因此走背景的寫法。 */
    @Test
    void onlyScheduledTasksApplyWithoutQueuedPlugins() throws Exception {
        final Field commandsOnly = field("commandsOnly");
        final boolean before = commandsOnly.getBoolean(null);
        commandsOnly.setBoolean(null, true);
        try {
            assertFalse(onOwnThread(AsyncReads::mayApply));
            final Plugin owner = (Plugin)Proxy.newProxyInstance(AsyncReadsTest.class.getClassLoader(), new Class<?>[] {Plugin.class},
                (proxy, method, arguments) -> method.getName().equals("getName") ? "AsyncNative" : null);
            final Callable<Boolean> getsHandle = new PluginLoader("AsyncNative").load(GetsHandle.class);
            // 標示支援的外掛用 BukkitScheduler 排的非同步工作照樣放行
            assertTrue(onOwnThread(() -> {
                AsyncReads.enterTask(owner);
                try {
                    return AsyncReads.mayApply() && getsHandle.call();
                } finally {
                    AsyncReads.exitTask();
                }
            }));
        } finally {
            commandsOnly.setBoolean(null, before);
        }
        assertTrue(onOwnThread(AsyncReads::mayApply));
        assertFalse(onRegionThread(AsyncReads::mayApply));
    }
}
