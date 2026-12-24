package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 排隊外掛的函式庫載入器。 */
class RewritingLoaderTest {

    private static final int CLASSES = 20;

    /** 會被改寫。 */
    public static final class Rewritten {

        public static Thread current() {
            return Thread.currentThread();
        }
    }

    /** 不用改寫。 */
    public static final class Plain {}

    @TempDir
    Path folder;

    private static byte[] jar(final boolean multiRelease) throws Exception {
        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_TITLE, "sample");
        if (multiRelease) {
            manifest.getMainAttributes().put(Attributes.Name.MULTI_RELEASE, "true");
        }
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JarOutputStream out = new JarOutputStream(bytes, manifest)) {
            for (int i = 0; i < CLASSES; ++i) {
                for (final Class<?> type : new Class<?>[] {Rewritten.class, Plain.class}) {
                    final String name = "sample/" + type.getSimpleName() + i;
                    out.putNextEntry(new JarEntry((multiRelease ? "META-INF/versions/9/" : "") + name + ".class"));
                    out.write(PluginEnvironmentTest.renamed(type, name));
                }
            }
        }
        return bytes.toByteArray();
    }

    private RewritingLoader open(final Path file, final boolean multiRelease) throws Exception {
        Files.write(file, jar(multiRelease));
        return new RewritingLoader(new URL[] {file.toUri().toURL()}, RewritingLoaderTest.class.getClassLoader());
    }

    @Test
    void opensEachJarOnce() throws Exception {
        final Path file = this.folder.resolve("library.jar");
        Files.write(file, jar(false));
        final AtomicInteger opened = new AtomicInteger();
        final URLStreamHandler handler = new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(final URL url) throws IOException {
                return new CountedConnection(url, opened);
            }
        };
        try (RewritingLoader loader = new RewritingLoader(new URL[] {file.toUri().toURL()}, RewritingLoaderTest.class.getClassLoader(),
            protocol -> protocol.equals("jar") ? handler : null)) {
            for (int i = 0; i < CLASSES; ++i) {
                assertSame(loader, loader.loadClass("sample.Rewritten" + i).getClassLoader());
                assertSame(loader, loader.loadClass("sample.Plain" + i).getClassLoader());
            }
        }
        assertEquals(1, opened.get());
    }

    private static final class CountedConnection extends JarURLConnection {

        private final AtomicInteger opened;
        private JarFile jar;

        CountedConnection(final URL url, final AtomicInteger opened) throws IOException {
            super(url);
            this.opened = opened;
        }

        @Override
        public void connect() throws IOException {
            if (this.jar == null) {
                this.opened.incrementAndGet();
                this.jar = new JarFile(this.getJarFileURL().getPath());
            }
        }

        @Override
        public JarFile getJarFile() throws IOException {
            this.connect();
            return this.jar;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            this.connect();
            final byte[] bytes;
            try (JarFile file = this.jar; InputStream in = file.getInputStream(this.getJarEntry())) {
                bytes = in.readAllBytes();
            }
            this.jar = null;
            return new ByteArrayInputStream(bytes);
        }
    }

    @Test
    void closingReleasesTheFile() throws Exception {
        final Path file = this.folder.resolve("library.jar");
        final RewritingLoader loader = this.open(file, false);
        loader.loadClass("sample.Rewritten0");
        loader.close();
        Files.delete(file); // Windows 上還開著就刪不掉
        assertThrows(ClassNotFoundException.class, () -> loader.loadClass("sample.Rewritten1"));
        loader.close();
    }

    @Test
    void keepsPackageAndSource() throws Exception {
        for (final boolean multiRelease : new boolean[] {false, true}) {
            final Path file = this.folder.resolve("library-" + multiRelease + ".jar");
            try (RewritingLoader loader = this.open(file, multiRelease)) {
                final Class<?> type = loader.loadClass("sample.Rewritten0");
                assertEquals("sample", type.getPackage().getImplementationTitle());
                assertEquals(file, Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()));
                assertEquals(loader.loadClass("sample.Plain0").getProtectionDomain().getCodeSource().getLocation(),
                    type.getProtectionDomain().getCodeSource().getLocation());
            }
        }
    }

    @Test
    void readsAReplacedFile() throws Exception {
        final Path file = this.folder.resolve("library.jar");
        for (int round = 0; round < 2; ++round) {
            try (RewritingLoader loader = this.open(file, false)) {
                assertSame(loader, loader.loadClass("sample.Rewritten" + round).getClassLoader());
            } catch (final IOException e) {
                throw new AssertionError("第 " + round + " 次", e);
            }
        }
    }
}
