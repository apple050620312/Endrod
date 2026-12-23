package lightcone.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CatchUpTest {

    /** 落後 {@code behind} 個 tick 時，總共會跑幾次才追上。 */
    private static int runs(long behind, final int catchUp) {
        int runs = 0;
        while (behind > 0L) {
            behind -= CatchUp.ticksToConsume(behind, catchUp);
            ++runs;
        }
        return runs;
    }

    @Test
    void 不補跑時一次消化全部() {
        assertEquals(1, runs(20, 1));
        assertEquals(1, runs(20, 0));
    }

    @Test
    void 補跑的次數不超過設定() {
        assertEquals(5, runs(20, 5));
        assertEquals(5, runs(5, 5));
        assertEquals(3, runs(3, 5));
        assertEquals(1, runs(1, 5));
    }
}
