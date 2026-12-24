package lightcone.plugin;

import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandlerFactory;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 排隊的外掛的函式庫也要改寫，否則同一條執行緒在外掛與函式庫眼中會是不同的物件。伺服器替外掛下載的函式庫，和外掛自己用
 * {@link URLClassLoader} 載入的 jar 都用這個載入器。不需要改寫的類別由原本的方法處理。
 */
public class RewritingLoader extends URLClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    /** 改寫後的類別會用到的。 */
    private static final Set<String> OWN = Set.of(MainThread.class.getName(), MainThreadLocal.class.getName(),
        MainThreadLocal.Inheritable.class.getName(), PaperView.class.getName(), RewritingLoader.class.getName());

    private final Map<String, JarFile> jars = new HashMap<>();
    private boolean closed;

    public RewritingLoader(final URL[] urls) {
        super(urls);
    }

    public RewritingLoader(final URL[] urls, final ClassLoader parent) {
        super(urls, parent);
    }

    public RewritingLoader(final URL[] urls, final ClassLoader parent, final URLStreamHandlerFactory factory) {
        super(urls, parent, factory);
    }

    public RewritingLoader(final String name, final URL[] urls, final ClassLoader parent) {
        super(name, urls, parent);
    }

    public RewritingLoader(final String name, final URL[] urls, final ClassLoader parent, final URLStreamHandlerFactory factory) {
        super(name, urls, parent, factory);
    }

    /** 取代 {@link URLClassLoader#newInstance(URL[])}。 */
    public static URLClassLoader newInstance(final URL[] urls) {
        return new RewritingLoader(urls);
    }

    /** 取代 {@link URLClassLoader#newInstance(URL[], ClassLoader)}。 */
    public static URLClassLoader newInstance(final URL[] urls, final ClassLoader parent) {
        return new RewritingLoader(urls, parent);
    }

    @Override
    protected Class<?> findClass(final String name) throws ClassNotFoundException {
        if (OWN.contains(name)) {
            return Class.forName(name, false, RewritingLoader.class.getClassLoader()); // 上層不是伺服器時，改寫後的類別也要找得到
        }
        final String path = name.replace('.', '/').concat(".class");
        final URL url = this.findResource(path);
        if (url == null) {
            return super.findClass(name);
        }
        final byte[] rewritten;
        URL source = url;
        CodeSigner[] signers = null;
        Manifest manifest = null;
        try {
            final URLConnection connection = url.openConnection();
            connection.setUseCaches(false); // 同一個路徑的 jar 可能被外掛換成新的
            final JarFile jar = connection instanceof final JarURLConnection inJar ? this.open(inJar) : null;
            final JarEntry entry = jar == null ? null : jar.getJarEntry(((JarURLConnection)connection).getEntryName());
            if (jar != null && entry == null) {
                return super.findClass(name);
            }
            final byte[] original;
            try (var in = entry == null ? connection.getInputStream() : jar.getInputStream(entry)) {
                original = in.readAllBytes();
            }
            rewritten = PaperView.rewrite(name, original);
            if (rewritten == original) {
                return super.findClass(name);
            }
            if (entry != null) {
                source = ((JarURLConnection)connection).getJarFileURL();
                signers = entry.getCodeSigners(); // 讀完內容之後才有
                manifest = jar.getManifest();
            }
        } catch (final IOException | IllegalStateException e) { // 後者是載入器同時被關閉
            return super.findClass(name);
        }
        final int dot = name.lastIndexOf('.');
        if (dot != -1 && this.getDefinedPackage(name.substring(0, dot)) == null) {
            final String owner = name.substring(0, dot);
            try {
                if (manifest == null) {
                    this.definePackage(owner, null, null, null, null, null, null, null);
                } else {
                    this.definePackage(owner, manifest, source);
                }
            } catch (final IllegalArgumentException e) {
                // 別的執行緒剛好先定義了
            }
        }
        return this.defineClass(name, rewritten, 0, rewritten.length, new CodeSource(source, signers));
    }

    /** 每個 jar 只開一次：有簽章的 jar 每次打開都要重新驗證整份清單，逐個類別打開時，一個函式庫就要好幾秒。 */
    private JarFile open(final JarURLConnection connection) throws IOException {
        final String key = connection.getJarFileURL().toExternalForm();
        synchronized (this.jars) {
            JarFile jar = this.jars.get(key);
            if (jar == null) {
                if (this.closed) {
                    throw new IOException("載入器已經關閉");
                }
                jar = connection.getJarFile();
                this.jars.put(key, jar);
            }
            return jar;
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        try {
            super.close();
        } catch (final IOException e) {
            failure = e;
        }
        synchronized (this.jars) {
            this.closed = true;
            for (final JarFile jar : this.jars.values()) {
                try {
                    jar.close();
                } catch (final IOException e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
            this.jars.clear();
        }
        if (failure != null) {
            throw failure;
        }
    }
}
