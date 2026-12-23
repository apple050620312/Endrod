package lightcone.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetentionWatchTest {

    @Test
    void onlyReportsObjectsSomebodyKeeps() throws Exception {
        final RetentionWatch<Object> watch = new RetentionWatch<>();
        final List<Object> leak = new ArrayList<>();
        for (int i = 0; i < 100; ++i) {
            final Object value = new byte[1000];
            watch.track(value, "p" + i);
            if (i % 10 == 0) {
                leak.add(value);
            }
        }
        System.gc();
        Thread.sleep(50);
        final List<RetentionWatch.Retained> retained = watch.retained();
        assertEquals(10, retained.size());
        assertTrue(retained.stream().allMatch(RetentionWatch.Retained::collected));
        assertEquals("p0", retained.getFirst().name());
        assertTrue(retained.getFirst().ageMillis() >= retained.getLast().ageMillis());
        leak.clear();
        System.gc();
        Thread.sleep(50);
        assertEquals(List.of(), watch.retained());
    }

    @Test
    void notCollectedYetIsNotReportedAsKept() {
        final RetentionWatch<Object> watch = new RetentionWatch<>();
        final Object value = new Object();
        watch.track(value, "p");
        assertEquals(1, watch.retained().size());
        assertFalse(watch.retained().getFirst().collected());
        java.lang.ref.Reference.reachabilityFence(value);
    }
}
