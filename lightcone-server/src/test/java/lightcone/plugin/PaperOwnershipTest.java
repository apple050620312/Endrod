package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 排隊的外掛詢問位置或實體歸不歸目前的執行緒管時，得到和 Paper 主執行緒相同的答案。 */
class PaperOwnershipTest {

    @TempDir
    Path dir;
    private BooleanSupplier queued;
    private BooleanSupplier supported;
    private Object mainBefore;

    /** 由外掛的類別載入器載入，模擬外掛直接詢問。 */
    public static final class Asker implements BooleanSupplier {
        @Override
        public boolean getAsBoolean() {
            return PaperView.ownsEverything();
        }
    }

    private static BooleanSupplier asker(final PluginDescriptionFile meta) throws Exception {
        final String name = Asker.class.getName();
        final ClassLoader own = PaperOwnershipTest.class.getClassLoader();
        final ClassLoader loader = new ClassLoader(PaperView.parentFor(meta, own)) {
            @Override
            protected Class<?> findClass(final String wanted) throws ClassNotFoundException {
                throw new ClassNotFoundException(wanted);
            }

            @Override
            protected Class<?> loadClass(final String wanted, final boolean resolve) throws ClassNotFoundException {
                if (!wanted.equals(name)) {
                    return super.loadClass(wanted, resolve);
                }
                try (InputStream in = own.getResourceAsStream(name.replace('.', '/') + ".class")) {
                    final byte[] code = in.readAllBytes();
                    return this.defineClass(name, code, 0, code.length);
                } catch (final IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        };
        return (BooleanSupplier)loader.loadClass(name).getConstructor().newInstance();
    }

    private static PluginDescriptionFile meta(final String name, final boolean supported) throws Exception {
        final PluginDescriptionFile meta = new PluginDescriptionFile(new StringReader(
            "name: " + name + "\nversion: '1'\nmain: x.Main\nfolia-supported: " + supported + "\n"));
        assertTrue(PluginTiers.admit(meta));
        return meta;
    }

    private static Field main() throws Exception {
        final Field main = MainThread.class.getDeclaredField("main");
        main.setAccessible(true);
        return main;
    }

    @BeforeEach
    void start() throws Exception {
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
        this.mainBefore = main().get(null);
        MainThread.bind(new Thread("Server thread"));
        this.queued = asker(meta("ownership", false));
        this.supported = asker(meta("supported", true));
    }

    @AfterEach
    void stop() throws Exception {
        main().set(null, this.mainBefore);
        final Field queued = PluginTiers.class.getDeclaredField("QUEUED");
        queued.setAccessible(true);
        ((Set<?>)queued.get(null)).clear();
        final Field active = PluginTiers.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(null, false);
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private static boolean region(final Callable<Boolean> code) throws Exception {
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        new TickThread(() -> {
            try {
                result.complete(code.call());
            } catch (final Throwable e) {
                result.completeExceptionally(e);
            }
        }, "region").start();
        return result.get(30L, TimeUnit.SECONDS);
    }

    /** 在區域的執行緒上持有執行權，也就是監聽器、指令與排程工作執行時的狀態。 */
    private static boolean held(final BooleanSupplier code) throws Exception {
        return region(() -> {
            final PluginCalls.Scope scope = PluginCalls.begin("ownership", false);
            try {
                return code.getAsBoolean();
            } finally {
                PluginCalls.exit(scope);
            }
        });
    }

    @Test
    void 排隊的外掛執行時擁有全部() throws Exception {
        assertTrue(held(this.queued));
    }

    @Test
    void 伺服器與標示支援的外掛得到真正的答案() throws Exception {
        assertEquals(false, held(this.supported));
        assertEquals(false, held(PaperView::ownsEverything));
        // 外掛引起、但由伺服器自己詢問
        assertEquals(false, held(new BooleanSupplier() {
            @Override
            public boolean getAsBoolean() {
                return PaperView.ownsEverything();
            }
        }));
    }

    @Test
    void 沒有執行權時得到真正的答案() throws Exception {
        assertEquals(false, region(this.queued::getAsBoolean));
        assertEquals(false, this.queued.getAsBoolean());
    }

    /** 標示支援的外掛在排隊的外掛觸發的事件裡，直接呼叫排隊的外掛：這時只能靠借用存取別的區域。 */
    @Test
    void 不能借用時由標示支援的外掛呼叫不算擁有() throws Exception {
        final BooleanSupplier called = () -> {
            final PluginContext context = PluginContext.current();
            context.suspended = true;
            try {
                return this.queued.getAsBoolean();
            } finally {
                context.suspended = false;
            }
        };
        assertTrue(held(called));
        final Path file = this.dir.resolve("no-borrow.yml");
        Files.writeString(file, "plugins:\n  borrow-regions: false\n");
        LightConeConfig.load(file);
        assertEquals(false, held(called));
        assertTrue(held(this.queued));
    }

    @Test
    void 可以關閉() throws Exception {
        final Path file = this.dir.resolve("off.yml");
        Files.writeString(file, "plugins:\n  paper-ownership: false\n");
        LightConeConfig.load(file);
        assertEquals(false, held(this.queued));
    }
}
