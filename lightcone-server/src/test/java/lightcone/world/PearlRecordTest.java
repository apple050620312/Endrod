package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.CyclicBarrier;
import org.junit.jupiter.api.Test;

/** 登出帶走與命中同時發生時，剛好只有一方成立。 */
class PearlRecordTest {

    @Test
    void exactlyOneSideWins() throws Exception {
        final CyclicBarrier barrier = new CyclicBarrier(2);
        final int rounds = 20_000;
        final PearlRecord[] records = new PearlRecord[rounds];
        for (int i = 0; i < rounds; ++i) {
            records[i] = new PearlRecord(null);
        }
        final int[] wins = new int[2];
        final Thread other = new Thread(() -> {
            for (final PearlRecord record : records) {
                await(barrier);
                if (record.end()) {
                    wins[1]++;
                }
            }
        });
        other.start();
        for (final PearlRecord record : records) {
            await(barrier);
            if (record.take()) {
                wins[0]++;
            }
        }
        other.join();
        assertEquals(rounds, wins[0] + wins[1]);
    }

    @Test
    void endedPearlCannotBeTaken() {
        final PearlRecord record = new PearlRecord(null);
        record.end();
        assertFalse(record.take());
        assertEquals(PearlRecord.State.ENDED, record.state());
    }

    private static void await(final CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (final Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
