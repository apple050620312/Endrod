package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.plugin.java.PluginClassLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 執行中加入的函式庫改寫之後，類別的來源要和沒有改寫時相同。 */
class LibraryClassesTest {

    @TempDir
    Path dir;

    /** 會被改寫的類別。 */
    public static final class Sample {
        public Class<?> find() throws ClassNotFoundException {
            return Class.forName("java.lang.String", false, Sample.class.getClassLoader());
        }
    }

    private static final class Plain {}

    private URL added(final Path root, final Class<?> type) throws Exception {
        final Path file = root.resolve(type.getName().replace('.', '/') + ".class");
        Files.createDirectories(file.getParent());
        try (var in = type.getClassLoader().getResourceAsStream(type.getName().replace('.', '/') + ".class")) {
            Files.write(file, in.readAllBytes());
        }
        return root.toUri().toURL();
    }

    @Test
    void 資料夾裡的類別來源是資料夾() throws Exception {
        final Path root = Files.createDirectories(this.dir.resolve("函式庫 1"));
        final URL url = this.added(root, Sample.class);
        final String name = Sample.class.getName();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {url}, null); LibraryClasses classes = new LibraryClasses()) {
            final PluginClassLoader.AddedClass found = classes.find(name, loader.findResource(name.replace('.', '/') + ".class"));
            assertNotNull(found);
            assertEquals(loader.loadClass(name).getProtectionDomain().getCodeSource(), found.source());
        }
    }

    @Test
    void 不需要改寫的照原本的方式載入() throws Exception {
        final URL url = this.added(this.dir, Plain.class);
        final String name = Plain.class.getName();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {url}, null); LibraryClasses classes = new LibraryClasses()) {
            assertNull(classes.find(name, loader.findResource(name.replace('.', '/') + ".class")));
        }
    }
}
