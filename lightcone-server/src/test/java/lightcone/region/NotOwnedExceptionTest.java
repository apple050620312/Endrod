package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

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
}
