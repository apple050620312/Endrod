package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lightcone.config.LightConeConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotOwnedExceptionTest {

    @Test
    void 只有擁有權例外才算沒有壞() {
        assertTrue(NotOwnedException.causedBy(new NotOwnedException("x")));
        assertTrue(NotOwnedException.causedBy(new RuntimeException(new RuntimeException(new NotOwnedException("x")))));
        assertFalse(NotOwnedException.causedBy(new IllegalStateException("x")));
        assertFalse(NotOwnedException.causedBy(new NullPointerException()));
        assertFalse(NotOwnedException.causedBy(null));
    }

    @Test
    void 循環的原因鏈不會卡住() {
        final RuntimeException a = new RuntimeException("a");
        final RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertFalse(NotOwnedException.causedBy(a));
    }

    @Test
    void 連續失敗太多次就交回原本的流程() {
        assertTrue(NotOwnedException.keepConnection(new NotOwnedException("x"), 1, "p"));
        assertFalse(NotOwnedException.keepConnection(new NotOwnedException("x"), NotOwnedException.MAX_CONNECTION_FAILURES + 1, "p"));
        assertFalse(NotOwnedException.keepConnection(new IllegalStateException("x"), 1, "p"));
    }

    @Test
    void 做到一半碰到別的區域時先收拾再丟出() {
        final NotOwnedException thrown = new NotOwnedException("x");
        assertEquals(1, recoveries(thrown));
        assertEquals(0, recoveries(new IllegalStateException("x")));
        assertSame(thrown, assertThrows(NotOwnedException.class, () -> NotOwnedException.orElse(() -> {
            throw thrown;
        }, () -> {
            throw new IllegalStateException("收拾失敗");
        })));
    }

    @Test
    void 關閉時不略過也不收拾(@TempDir final Path dir) throws IOException {
        final NotOwnedException thrown = new NotOwnedException("x");
        assertFalse(NotOwnedException.skipTask("測試", null, null, new IllegalStateException("x")));
        try {
            LightConeConfig.load(Files.writeString(dir.resolve("lightcone.yml"), "regions:\n  skip-failed-tasks: false\n"));
            assertFalse(NotOwnedException.skipTask("測試", null, null, thrown));
            assertEquals(0, recoveries(thrown));
        } finally {
            LightConeConfig.load(dir.resolve("defaults.yml"));
        }
    }

    private static int recoveries(final RuntimeException thrown) {
        final int[] count = {0};
        assertSame(thrown, assertThrows(RuntimeException.class, () -> NotOwnedException.orElse(() -> {
            throw thrown;
        }, () -> ++count[0])));
        return count[0];
    }
}
