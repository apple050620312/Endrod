package lightcone.plugin;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Set;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.java.PluginClassLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 排隊的外掛看到的伺服器類別，和 Paper 相同。
 *
 * <p>許多外掛用 {@code Class.forName} 查區域執行緒的類別，查得到就改用區域排程，但那些分支沒有準備給排隊執行使用。
 * 這一層放在外掛（與它的函式庫）和伺服器的類別載入器之間，Paper 沒有的類別一律回答找不到，其餘原樣轉交。
 * 直接使用排程、判斷伺服器名稱的外掛看到的答案也要一致，見 {@link #isPaperCaller()}。
 */
public final class PaperView extends ClassLoader implements PluginClassLoader.AddedClassSource, PluginClassLoader.MissingClassMessage {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    private static final String REGIONS = "io.papermc.paper.threadedregions.";
    /**
     * 上面的套件裡 Paper 26.3 也有的類別，逐一比對兩邊的 jar 得到。用允許清單，之後多出來的類別才不會漏掉。
     * 更新 Minecraft 版本時要重新比對。
     */
    private static final Set<String> SHARED = Set.of(
        "EntityScheduler",
        "EntityScheduler$EntitySchedulerTickList",
        "EntityScheduler$ScheduledTask",
        "RegionizedServerInitEvent",
        "TickRegions",
        "package-info",
        "scheduler.AsyncScheduler",
        "scheduler.EntityScheduler",
        "scheduler.FallbackRegionScheduler",
        "scheduler.FoliaAsyncScheduler",
        "scheduler.FoliaAsyncScheduler$1",
        "scheduler.FoliaAsyncScheduler$2",
        "scheduler.FoliaAsyncScheduler$AsyncScheduledTask",
        "scheduler.FoliaEntityScheduler",
        "scheduler.FoliaEntityScheduler$EntityScheduledTask",
        "scheduler.FoliaGlobalRegionScheduler",
        "scheduler.FoliaGlobalRegionScheduler$GlobalScheduledTask",
        "scheduler.GlobalRegionScheduler",
        "scheduler.RegionScheduler",
        "scheduler.ScheduledTask",
        "scheduler.ScheduledTask$CancelledState",
        "scheduler.ScheduledTask$ExecutionState"
    );
    /** 這個套件的其他類別來自 Paper 也有的函式庫。 */
    private static final String PROFILER = "ca.spottedleaf.leafprofiler.";
    private static final Set<String> PROFILER_ONLY_HERE = Set.of("LProfilerRegistry", "RegionizedProfiler");

    private static final String SELF = "lightcone/plugin/PaperView";
    private static final byte[] FOR_NAME = "forName".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LOAD_CLASS = "loadClass".getBytes(StandardCharsets.US_ASCII);

    static final PaperView INSTANCE = new PaperView(PaperView.class.getClassLoader());

    private final ClassLoader server;

    private PaperView(final ClassLoader server) {
        super("PaperView", server);
        this.server = server;
    }

    /** 建立外掛的類別載入器時用的父載入器。要在 {@link PluginTiers#admit} 之後呼叫。 */
    public static ClassLoader parentFor(final PluginMeta meta, final ClassLoader server) {
        if (PluginTiers.isQueued(meta)) {
            return INSTANCE;
        }
        return LightConeConfig.get().plugins.canvasApi() ? server : CanvasView.INSTANCE;
    }

    /** 函式庫的載入器由 API 模組建立，父載入器固定是伺服器，所以要換成同樣內容、不同父載入器的一個。 */
    public static ClassLoader librariesFor(final PluginMeta meta, final ClassLoader libraries) throws IOException {
        final ClassLoader server = PaperView.class.getClassLoader();
        final ClassLoader parent = parentFor(meta, server);
        if (parent == server || !(libraries instanceof URLClassLoader original)) {
            return libraries;
        }
        final URLClassLoader replaced = librariesFor(meta, original.getURLs(), parent);
        original.close();
        return replaced;
    }

    public static URLClassLoader librariesFor(final PluginMeta meta, final URL[] libraries, final ClassLoader parent) {
        return PluginTiers.isQueued(meta) && LightConeConfig.get().plugins.sharedMainThread()
            ? new RewritingLoader(libraries, parent) : new URLClassLoader(libraries, parent);
    }

    /** 外掛在執行中用 {@code addURL} 加進自己載入器的函式庫，和伺服器替它下載的一樣處理。 */
    @Override
    public PluginClassLoader.AddedClasses addedClasses() {
        return LightConeConfig.get().plugins.sharedMainThread() ? new LibraryClasses() : null;
    }

    @Override
    public String missingMessage(final String name) {
        return CanvasView.missing(name);
    }

    public static boolean isHidden(final String name) {
        if (CanvasView.isCanvas(name)) {
            return true;
        }
        if (name.startsWith(REGIONS)) {
            return !SHARED.contains(name.substring(REGIONS.length()));
        }
        if (name.startsWith(PROFILER)) {
            final int nested = name.indexOf('$');
            return PROFILER_ONLY_HERE.contains(name.substring(PROFILER.length(), nested < 0 ? name.length() : nested));
        }
        return false;
    }

    private static boolean isHiddenResource(final String path) {
        return path.endsWith(".class") && isHidden(path.substring(0, path.length() - ".class".length()).replace('/', '.'));
    }

    @Override
    protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
        if (isHidden(name) && !CanvasView.isForProxy(name)) {
            throw new ClassNotFoundException(name);
        }
        return this.server.loadClass(name);
    }

    @Override
    public URL getResource(final String name) {
        return isHiddenResource(name) ? null : super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(final String name) throws IOException {
        return isHiddenResource(name) ? Collections.emptyEnumeration() : super.getResources(name);
    }

    /**
     * 直接詢問伺服器資訊的是不是排隊的外掛或它的函式庫。要走訪堆疊，只能用在不常呼叫的地方。
     *
     * <p>只看最近的呼叫者：伺服器自己產生當機報告等內容時，即使是外掛引起的，也要得到真正的名稱。
     */
    public static boolean isPaperCaller() {
        return PluginTiers.hasQueued() && StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
            .map(StackWalker.StackFrame::getDeclaringClass)
            .filter(type -> !isRelay(type))
            .findFirst()
            .map(type -> usesView(type.getClassLoader()))
            .orElse(false));
    }

    /**
     * 目前的執行緒對詢問者來說是否擁有所有位置與實體。Paper 的主執行緒擁有全部，所以那裡的外掛常用
     * {@code isOwnedByCurrentRegion} 決定要不要做，得到 false 就直接放棄。排隊的外掛執行時能存取所有區域，答案也要一樣。
     *
     * <p>只在真正的檢查回答 false 之後呼叫。伺服器自己與標示支援的外掛仍然得到真正的答案，關閉伺服器時停用外掛除外。標示支援的外掛在事件裡直接呼叫
     * 排隊的外掛時，要靠 {@code plugins.borrow-regions} 才能存取，關閉時就不能回答 true。
     */
    public static boolean ownsEverything() {
        final LightConeConfig.Plugins config = LightConeConfig.get().plugins;
        return PluginTiers.hasQueued() && config.paperOwnership() && MainThread.isCurrent()
            && (config.borrowRegions() || !PluginContext.current().suspended) && isPaperCaller()
            || StoppingServer.ownsEverything();
    }

    /** 只負責轉交詢問的類別。JDK 的類別也算，外掛可能用反射呼叫。 */
    private static boolean isRelay(final Class<?> type) {
        final ClassLoader loader = type.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader() || type == PaperView.class
            || type == org.bukkit.Bukkit.class || type == org.bukkit.craftbukkit.CraftServer.class
            || type.getName().equals("io.papermc.paper.ServerBuildInfoImpl");
    }

    private static boolean usesView(final ClassLoader start) {
        for (ClassLoader loader = start; loader != null; loader = loader.getParent()) {
            if (loader == INSTANCE) {
                return true;
            }
        }
        return false;
    }

    /** 載入排隊的外掛的類別時呼叫。沒有用到的類別不會重新產生。 */
    public static byte[] rewrite(final PluginMeta meta, final byte[] bytecode) {
        return PluginTiers.isQueued(meta) ? rewrite(meta.getName(), bytecode) : bytecode;
    }

    /** @param source 只在失敗時顯示 */
    static byte[] rewrite(final String source, final byte[] bytecode) {
        final boolean lookups = contains(bytecode, FOR_NAME) || contains(bytecode, LOAD_CLASS);
        final boolean threads = LightConeConfig.get().plugins.sharedMainThread() && MainThreadCalls.mayUse(bytecode);
        if (!lookups && !threads) {
            return bytecode;
        }
        try {
            final ClassReader reader = new ClassReader(bytecode);
            final ClassWriter writer = new ClassWriter(reader, 0);
            final boolean[] changed = new boolean[1];
            ClassVisitor visitor = writer;
            if (lookups) {
                visitor = new Lookups(visitor, changed);
            }
            if (threads) {
                visitor = new MainThreadCalls(visitor, changed);
            }
            reader.accept(visitor, 0);
            return changed[0] ? writer.toByteArray() : bytecode;
        } catch (final RuntimeException e) {
            LogUtils.getClassLogger().warn("無法改寫 {} 的類別，它看到的伺服器可能和 Paper 不同", source, e);
            return bytecode;
        }
    }

    /** 外掛指定用伺服器的載入器查類別時不會經過這一層，所以改寫那兩種呼叫。 */
    private static final class Lookups extends ClassVisitor {
        private final boolean[] changed;

        private Lookups(final ClassVisitor next, final boolean[] changed) {
            super(Opcodes.ASM9, next);
            this.changed = changed;
        }

        @Override
        public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
            final boolean[] changed = this.changed;
            return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
                @Override
                public void visitMethodInsn(final int opcode, final String owner, final String name, final String descriptor, final boolean isInterface) {
                    if (opcode == Opcodes.INVOKESTATIC && owner.equals("java/lang/Class") && name.equals("forName")
                        && descriptor.equals("(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;")) {
                        changed[0] = true;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "forName", descriptor, false);
                    } else if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals("java/lang/ClassLoader") && name.equals("loadClass")
                        && descriptor.equals("(Ljava/lang/String;)Ljava/lang/Class;")) {
                        changed[0] = true;
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, SELF, "loadClass", "(Ljava/lang/ClassLoader;Ljava/lang/String;)Ljava/lang/Class;", false);
                    } else {
                        super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                    }
                }
            };
        }
    }

    static boolean contains(final byte[] bytes, final byte[] wanted) {
        outer:
        for (int i = 0, end = bytes.length - wanted.length; i <= end; i++) {
            for (int k = 0; k < wanted.length; k++) {
                if (bytes[i + k] != wanted[k]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /** 由改寫後的外掛呼叫，取代 {@link Class#forName(String, boolean, ClassLoader)}。 */
    public static Class<?> forName(final String name, final boolean initialize, final ClassLoader loader) throws ClassNotFoundException {
        if (isHidden(name)) {
            throw new ClassNotFoundException(name);
        }
        return Class.forName(name, initialize, loader);
    }

    /** 由改寫後的外掛呼叫，取代 {@link ClassLoader#loadClass(String)}。 */
    public static Class<?> loadClass(final ClassLoader loader, final String name) throws ClassNotFoundException {
        if (isHidden(name)) {
            throw new ClassNotFoundException(name);
        }
        return loader.loadClass(name);
    }
}
