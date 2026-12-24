package lightcone.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fakeapi.Item;
import fakeapi.Regions;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 用假的世界測試檢查邏輯與改寫結果，不需要伺服器。 */
class AuditTest {

    private static final class FakeModel implements WorldModel {
        @Override
        public boolean isLoose(final Object target) {
            return ((Item)target).loose();
        }

        @Override
        public boolean isLive(final Object root) {
            return root instanceof Item item && item.live();
        }

        @Override
        public boolean belongsTo(final Object root, final ThreadState.Access access) {
            return ((Item)root).region().equals("*") || ((Item)root).region().equals(access.region());
        }

        @Override
        public Object regionOf(final Object root) {
            return ((Item)root).region();
        }

        @Override
        public ThreadState.Access currentRegion() {
            final String region = Regions.CURRENT.get();
            return region == null ? null : new ThreadState.Access(region, region);
        }

        @Override
        public boolean ownsEverything(final Thread thread) {
            return false;
        }

        @Override
        public String describe(final Object root) {
            return root.toString();
        }
    }

    private static final class Loader extends ClassLoader {
        private final AuditTransformer transformer;

        Loader(final AuditTransformer transformer) {
            super(AuditTest.class.getClassLoader());
            this.transformer = transformer;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("fake.")) {
                return super.loadClass(name, resolve);
            }
            synchronized (this.getClassLoadingLock(name)) {
                final Class<?> known = this.findLoadedClass(name);
                if (known != null) {
                    return known;
                }
                final String path = name.replace('.', '/');
                try (InputStream in = this.getResourceAsStream(path + ".class")) {
                    final byte[] bytes = in.readAllBytes();
                    final byte[] changed = this.transformer.transform(this, path, bytes);
                    final byte[] result = changed == null ? bytes : changed;
                    return this.defineClass(name, result, 0, result.length);
                } catch (final IOException ex) {
                    throw new ClassNotFoundException(name, ex);
                }
            }
        }
    }

    private static Targets.Hook hook(final String method, final Targets.Position position, final String call, final int argument) {
        return new Targets.Hook("fake/Scheduler", method, position, call, argument, false);
    }

    private static final Targets TARGETS = new Targets(
        List.of("fake/Thing", "fake/Stack"),
        List.of("fake/Part"),
        List.of(
            hook("tickTask", Targets.Position.RETURN, "tickTask", 0),
            hook("region", Targets.Position.RETURN, "tickingRegion", 0),
            hook("lock", Targets.Position.RETURN, "lockEnter", -1),
            hook("unlock", Targets.Position.ENTER, "lockExit", -1),
            hook("removed", Targets.Position.RETURN, "released", 0),
            hook("published", Targets.Position.ENTER, "published", -1),
            hook("phaseStart", Targets.Position.RETURN, "phaseEnter", -1),
            hook("phaseEnd", Targets.Position.ENTER, "phaseExit", -1),
            hook("switched", Targets.Position.RETURN, "switched", -1),
            hook("unitEnd", Targets.Position.ENTER, "unitEnd", -1),
            hook("await", Targets.Position.ENTER, "parkEnter", 0),
            hook("await", Targets.Position.FINALLY, "parkExit", -1)
        ),
        Map.of("fake/Part", Set.of("hidden")),
        "fake/FakeThread",
        Set.of("fake/Thing#borrowed")
    );

    private static String run(final String name, final String... allowed) {
        final AllowList allowList = new AllowList();
        allowList.load(List.of(allowed), "測試");
        final Report report = new Report(allowList, null);
        Auditor.install(new FakeModel(), report);
        try {
            new Loader(new AuditTransformer(TARGETS, report, false, false)).loadClass("fake.Cases").getMethod(name).invoke(null);
        } catch (final ReflectiveOperationException ex) {
            throw new AssertionError(ex.getCause() == null ? ex : ex.getCause());
        }
        final String text = report.text();
        assertTrue(!text.contains("工具內部錯誤") && !text.contains("工具警告"), text);
        return text;
    }

    @ParameterizedTest
    @ValueSource(strings = {"ownWrites", "foreignListOnlyRead", "notInWorld", "sequential", "handedOver", "mergeUnderLock", "looseHandedOver", "exclusiveClean", "exclusiveBeforeUnit", "borrowedPart"})
    void acceptsLegalWrites(final String name) {
        final String text = run(name);
        assertTrue(text.startsWith("AUDIT 違規 0 種 0 次"), text);
    }

    @ParameterizedTest
    @CsvSource({
        "foreignField, 沒有擁有權, fake.Thing#number, 1",
        "foreignWideField, 沒有擁有權, fake.Thing#wide, 1",
        "foreignSubclassField, 沒有擁有權, fake.SubThing#extra, 1",
        "foreignList, 沒有擁有權, fake.Thing#list, 1",
        "foreignListThroughLocal, 沒有擁有權, fake.Thing#list, 3",
        "foreignArray, 沒有擁有權, fake.Thing#array, 1",
        "foreignLongArray, 沒有擁有權, fake.Thing#longs, 1",
        "foreignPart, 沒有擁有權, fake.Part#map, 1",
        "foreignHiddenWrite, 沒有擁有權, fake.Part#hidden(), 1",
        "asyncWrite, 沒有擁有權, fake.Thing#number, 1",
        "simultaneous, 同時寫入, fake.Thing#number, 1",
        "looseSimultaneous, 同時寫入, fake.Stack#count, 1",
        "regionBusy, 沒有擁有權＋區域正由別的執行緒執行, fake.Thing#number, 1",
        "exceptionWhileParked, 沒有擁有權＋區域正由別的執行緒執行, fake.Thing#number, 1",
        "phaseWrite, 平行階段寫入, fake.Thing#number, 1",
        "phaseWorkerWrite, 沒有擁有權＋區域正由別的執行緒執行＋平行階段寫入, fake.Thing#number, 1",
        "exclusiveHalfway, 對方停在操作中途, fake.Thing#number, 1",
        "exclusiveNotifying, 對方停在通知外掛之前, fake.Thing#number, 1"
    })
    void reportsIllegalWrites(final String name, final String kinds, final String target, final int count) {
        final String text = run(name);
        assertTrue(text.startsWith("AUDIT 違規 1 種 " + count + " 次"), text);
        assertTrue(text.contains("[1] " + kinds + "  " + count + " 次"), text);
        assertTrue(text.contains("寫入 " + target + "\n"), text);
        assertTrue(text.contains("fake.Cases." + name) || text.contains("fake.Cases.lambda$" + name) || text.contains("fake.Cases.lambda$exclusive"), text);
    }

    @Test
    void allowListIsNarrow() {
        assertTrue(run("foreignField", "沒有擁有權 | fake.Thing#number | fake.Thing.setNumber < fake.Scheduler.tick | 測試").startsWith("AUDIT 違規 0 種 0 次，已允許 1 種 1 次"));
        assertTrue(run("foreignField", "沒有擁有權 | fake.Thing#number | fake.Thing.other | 測試").startsWith("AUDIT 違規 1 種"));
        assertTrue(run("foreignField", "沒有擁有權 | fake.Thing#wide | fake.Thing.setNumber | 測試").startsWith("AUDIT 違規 1 種"));
        // 多出一種違規就不算在允許範圍內
        assertTrue(run("regionBusy", "沒有擁有權 | fake.Thing#number | fake.Scheduler.tick | 測試").startsWith("AUDIT 違規 1 種"));
        assertThrows(IllegalArgumentException.class, () -> run("ownWrites", "沒有擁有權 | a#b | c.d | "));
    }

    @Test
    void untouchedClassesAreLeftAlone() throws IOException {
        final AuditTransformer transformer = new AuditTransformer(TARGETS, new Report(new AllowList(), null), false, false);
        try (InputStream in = AuditTest.class.getResourceAsStream("/fake/FakeThread.class")) {
            assertNotNull(transformer.transform(AuditTest.class.getClassLoader(), "fake/FakeThread", in.readAllBytes()));
        }
        try (InputStream in = AuditTest.class.getResourceAsStream("/fakeapi/Regions.class")) {
            assertNull(transformer.transform(AuditTest.class.getClassLoader(), "fakeapi/Regions", in.readAllBytes()));
        }
    }

    @Test
    void classLoadedBeforeTheAgentIsReported() {
        final Report report = new Report(new AllowList(), null);
        new AuditTransformer(TARGETS, report, false, false).reportMissing(fake.Thing.class);
        assertTrue(report.text().contains("工具警告：fake.Thing 沒有改寫"), report.text());
    }

    @Test
    void missingHookIsReported() {
        final Report report = new Report(new AllowList(), null);
        new AuditTransformer(TARGETS, report, false, false).reportMissing();
        assertEquals(12, report.text().lines().filter(line -> line.startsWith("工具警告：找不到 fake.Scheduler.")).count());
    }
}
