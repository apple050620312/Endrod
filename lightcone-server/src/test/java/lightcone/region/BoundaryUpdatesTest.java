package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BoundaryUpdatesTest {

    @Test
    void 碰到別的區域時只放棄這一筆() {
        final AtomicInteger done = new AtomicInteger();
        assertDoesNotThrow(() -> BoundaryUpdates.run(() -> {
            throw new NotOwnedException("測試");
        }, "測試"));
        assertDoesNotThrow(() -> BoundaryUpdates.run(() -> {
            throw new RuntimeException(new NotOwnedException("測試"));
        }, "測試"));
        BoundaryUpdates.run(done::incrementAndGet, "測試");
        assertEquals(1, done.get());
    }

    @Test
    void 其他例外照樣丟出() {
        assertThrows(ArithmeticException.class, () -> BoundaryUpdates.run(() -> {
            throw new ArithmeticException();
        }, "測試"));
    }
}
