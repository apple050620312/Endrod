package lightcone.event;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RespawnTurnTest {

    private final AtomicReference<RespawnTurn> slot = new AtomicReference<>();

    @Test
    void 事件之前被復活就不重生() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        assertTrue(turn.continues(this.slot, false));
        assertFalse(turn.continues(this.slot, true));
    }

    @Test
    void 事件裡補血仍要重生() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        turn.decide();
        assertTrue(turn.continues(this.slot, true));
    }

    @Test
    void 進行中再要求重生只處理第一次() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        assertNull(RespawnTurn.start(this.slot, null));
        turn.decide();
        assertNull(RespawnTurn.start(this.slot, null));
        assertTrue(turn.continues(this.slot, false));
    }

    @Test
    void 一直不能繼續時會放棄() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        int tries = 0;
        while (turn.retry()) {
            assertTrue(++tries < 10_000, "沒有上限");
        }
        assertTrue(tries >= 20, "短暫的等待不可以放棄");
    }

    @Test
    void 沒有重生完時不算用掉並且可以再重生() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        turn.decide();
        turn.end(this.slot);
        assertFalse(turn.used());
        assertFalse(turn.continues(this.slot, false));
        assertNotNull(RespawnTurn.start(this.slot, null));
    }

    @Test
    void 重生完才算用掉並且可以再重生() {
        final RespawnTurn turn = RespawnTurn.start(this.slot, null);
        turn.decide();
        RespawnTurn.use(this.slot);
        assertTrue(turn.used());
        assertFalse(turn.continues(this.slot, false));
        final RespawnTurn next = RespawnTurn.start(this.slot, null);
        assertNotNull(next);
        turn.end(this.slot); // 先前的收尾不可以清掉下一次
        assertTrue(next.continues(this.slot, false));
    }

    @Test
    void 片尾取代留下來的死亡重生() {
        final Object credits = new Object();
        final RespawnTurn dead = RespawnTurn.start(this.slot, null);
        dead.decide();
        final RespawnTurn leaving = RespawnTurn.start(this.slot, credits);
        assertNotNull(leaving);
        assertFalse(dead.continues(this.slot, true));
        assertNull(RespawnTurn.start(this.slot, credits));
        assertNull(RespawnTurn.start(this.slot, null));
        assertNotNull(RespawnTurn.start(this.slot, new Object()));
    }

    @Test
    void 沒有進行中的重生時標記用掉沒有作用() {
        RespawnTurn.use(this.slot);
        assertNull(this.slot.get());
    }
}
