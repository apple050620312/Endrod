package lightcone.plugin;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import lightcone.config.LightConeConfig;
import org.bukkit.plugin.java.PluginClassLoader;

/**
 * {@code plugins.canvas-api} 關閉時，標示支援的外掛看到的伺服器類別：沒有 Canvas 的 API，其餘不變。
 * 外掛自己帶的同名類別不受影響。
 */
public final class CanvasView extends ClassLoader implements PluginClassLoader.MissingClassMessage {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    private static final String CANVAS = "io.canvasmc.canvas.";

    static final CanvasView INSTANCE = new CanvasView(CanvasView.class.getClassLoader());

    private final ClassLoader server;

    private CanvasView(final ClassLoader server) {
        super("CanvasView", server);
        this.server = server;
    }

    static boolean isCanvas(final String name) {
        return name.startsWith(CANVAS);
    }

    /** 找不到類別時的訊息。被設定關掉的要說明原因，否則看起來像外掛壞了。 */
    static String missing(final String name) {
        return isCanvas(name) && !LightConeConfig.get().plugins.canvasApi()
            ? name + "（這是 Canvas 的外掛 API，config/lightcone.yml 的 plugins.canvas-api 已關閉）" : name;
    }

    @Override
    public String missingMessage(final String name) {
        return missing(name);
    }

    private static boolean isCanvasResource(final String path) {
        return path.endsWith(".class") && isCanvas(path.replace('/', '.'));
    }

    /**
     * JDK 替 {@code Server}、{@code World} 這些介面產生代理類別時，要找得到方法用到的每個類別，否則整個代理都建立不了。
     * 外掛自己查詢時仍然找不到，除了代理類別已經用過的那幾個：JVM 會記住結果，不再詢問載入器。要走訪堆疊，只在查詢這個套件時才做。
     *
     * @return {@code name} 是這個套件的類別，而且是 JDK 為了代理類別要求的
     */
    static boolean isForProxy(final String name) {
        return isCanvas(name) && StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
            .map(StackWalker.StackFrame::getDeclaringClass)
            .filter(type -> type != Class.class && type != CanvasView.class && !ClassLoader.class.isAssignableFrom(type))
            .findFirst()
            .map(type -> type.getNestHost() == Proxy.class || Proxy.isProxyClass(type))
            .orElse(false));
    }

    @Override
    protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
        if (isCanvas(name) && !isForProxy(name)) {
            throw new ClassNotFoundException(name);
        }
        return this.server.loadClass(name);
    }

    @Override
    public URL getResource(final String name) {
        return isCanvasResource(name) ? null : super.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(final String name) throws IOException {
        return isCanvasResource(name) ? Collections.emptyEnumeration() : super.getResources(name);
    }
}
