package lightcone.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionPaceTest {

    @Test
    void 要求到下一個tick才生效() {
        final RegionPace pace = new RegionPace();
        pace.pause();
        assertFalse(pace.isPaused());
        assertFalse(pace.beginTick());
        assertTrue(pace.isPaused());
        pace.play();
        pace.beginTick();
        assertFalse(pace.isPaused());
    }

    @Test
    void 衝刺剛好執行要求的次數() {
        final RegionPace pace = new RegionPace();
        pace.sprint(0);
        assertFalse(pace.beginTick());
        pace.sprint(3);
        for (int i = 0; i < 3; ++i) {
            assertTrue(pace.beginTick());
        }
        assertFalse(pace.isSprinting());
        assertFalse(pace.beginTick());
    }

    @Test
    void 可以提早結束衝刺() {
        final RegionPace pace = new RegionPace();
        pace.sprint(100);
        assertTrue(pace.beginTick());
        assertTrue(pace.isSprinting());
        pace.walk();
        assertFalse(pace.beginTick());
        assertFalse(pace.isSprinting());
    }

    @Test
    void 分割後各自獨立() {
        final RegionPace pace = new RegionPace();
        pace.pause();
        pace.sprint(5);
        pace.beginTick();
        final RegionPace copy = pace.copy();
        assertTrue(copy.isPaused());
        assertTrue(copy.isSprinting());
        copy.play();
        copy.walk();
        copy.beginTick();
        assertFalse(copy.isPaused());
        assertTrue(pace.isPaused());
        assertTrue(pace.isSprinting());
    }

    @Test
    void 分割時還沒生效的要求兩邊都要做() {
        final RegionPace pace = new RegionPace();
        pace.pause();
        pace.beginTick();
        pace.play();
        final RegionPace first = pace.copy();
        final RegionPace second = pace.copy();
        first.beginTick();
        second.beginTick();
        assertFalse(first.isPaused());
        assertFalse(second.isPaused());
    }

    @Test
    void 合併時接手還沒生效的要求() {
        final RegionPace from = new RegionPace();
        final RegionPace into = new RegionPace();
        into.pause();
        into.beginTick();
        from.play();
        from.sprint(2);
        into.takeRequests(from);
        assertTrue(into.beginTick());
        assertFalse(into.isPaused());
        assertFalse(from.beginTick());
    }

    @Test
    void 外掛停用時只解除它自己要求的() {
        final RegionPace pace = new RegionPace();
        pace.pause("甲");
        pace.pause("乙");
        pace.sprint(5, "乙");
        pace.beginTick();
        pace.forget("甲");
        pace.beginTick();
        assertTrue(pace.isPaused());
        assertTrue(pace.isSprinting());
        final RegionPace copy = pace.copy();
        copy.forget("乙");
        assertFalse(copy.beginTick());
        assertFalse(copy.isPaused());
        assertTrue(pace.isPaused());
    }
}
