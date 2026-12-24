package lightcone.plugin;

import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import org.bukkit.plugin.java.PluginClassLoader;

/** 一個載入器裡的函式庫類別。讀出來並改寫，由載入器自己定義。 */
final class LibraryClasses implements PluginClassLoader.AddedClasses {

    private final Map<String, JarFile> jars = new HashMap<>();
    private boolean closed;

    /** @return 不需要改寫或讀不到時是 {@code null}，由載入器原本的方法處理 */
    @Override
    public PluginClassLoader.AddedClass find(final String name, final URL url) {
        try {
            final URLConnection connection = url.openConnection();
            connection.setUseCaches(false); // 同一個路徑的 jar 可能被外掛換成新的
            final JarFile jar = connection instanceof final JarURLConnection inJar ? this.open(inJar) : null;
            final JarEntry entry = jar == null ? null : jar.getJarEntry(((JarURLConnection)connection).getEntryName());
            if (jar != null && entry == null) {
                return null;
            }
            final byte[] original;
            try (var in = entry == null ? connection.getInputStream() : jar.getInputStream(entry)) {
                original = in.readAllBytes();
            }
            final byte[] rewritten = PaperView.rewrite(name, original);
            if (rewritten == original) {
                return null;
            }
            if (entry == null) {
                return new PluginClassLoader.AddedClass(rewritten, new CodeSource(root(url, name), (CodeSigner[])null), null);
            }
            // 簽署者要讀完內容之後才有
            final CodeSource source = new CodeSource(((JarURLConnection)connection).getJarFileURL(), entry.getCodeSigners());
            return new PluginClassLoader.AddedClass(rewritten, source, jar.getManifest());
        } catch (final IOException | IllegalStateException e) { // 後者是載入器同時被關閉
            return null;
        }
    }

    /** 類別檔所在的資料夾是從哪裡加入的。用相對路徑往上找，編碼與自訂的協定都維持原樣。 */
    @SuppressWarnings("deprecation")
    private static URL root(final URL file, final String name) throws IOException {
        final int depth = (int)name.chars().filter(c -> c == '.').count();
        return new URL(file, depth == 0 ? "." : "../".repeat(depth));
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
