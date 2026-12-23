package lightcone.audit;

import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/** 把伺服器 jar 的每個類別改寫一遍，並用 JDK 的驗證器檢查。用法：VerifyServer 伺服器.jar */
public final class VerifyServer {

    public static void main(final String[] arguments) throws Exception {
        final ClassLoader loader = VerifyServer.class.getClassLoader();
        final Report report = new Report(new AllowList(), null);
        final AuditTransformer transformer = new AuditTransformer(Targets.server(), report, arguments.length > 1, false);
        final ClassFile verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(
            ClassHierarchyResolver.ofResourceParsing(loader).orElse(ClassHierarchyResolver.defaultResolver())));
        int total = 0;
        int changed = 0;
        int broken = 0;
        final long start = System.nanoTime();
        long transformNanos = 0L;
        try (JarFile jar = new JarFile(new File(arguments[0]))) {
            for (final JarEntry entry : (Iterable<JarEntry>)jar.stream()::iterator) {
                if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF/")) {
                    continue;
                }
                ++total;
                final byte[] bytes = jar.getInputStream(entry).readAllBytes();
                final String name = entry.getName().substring(0, entry.getName().length() - 6);
                final long before = System.nanoTime();
                final byte[] result = transformer.transform(loader, name, null, null, bytes);
                transformNanos += System.nanoTime() - before;
                if (result == null) {
                    continue;
                }
                ++changed;
                final var errors = verifier.verify(result);
                if (!errors.isEmpty() && verifier.verify(bytes).isEmpty()) {
                    ++broken;
                    if (broken <= 10) {
                        System.out.println(name + "：" + errors.getFirst().getMessage());
                    }
                }
            }
        }
        transformer.reportMissing();
        System.out.println(Path.of(arguments[0]).getFileName() + "：" + total + " 個類別，改寫 " + changed + " 個，插入 " + Sites.count() + " 處，無法通過驗證 " + broken
            + " 個，改寫 " + transformNanos / 1_000_000L + " ms，全部 " + (System.nanoTime() - start) / 1_000_000L + " ms");
        report.text().lines().filter(line -> line.startsWith("工具")).forEach(System.out::println);
        if (broken != 0) {
            System.exit(1);
        }
    }
}
