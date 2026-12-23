package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Codec;
import com.mojang.serialization.JavaOps;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 其他執行緒持續修改時，編碼結果仍要是某一刻的完整內容。 */
class LockedCodecTest {

    /** 兩個欄位永遠相同，和亂數狀態一樣要一起讀取才有意義。 */
    private static final class Pair {
        private long first;
        private long second;

        private synchronized void advance() {
            this.first++;
            Thread.onSpinWait();
            this.second++;
        }
    }

    private static final Codec<Pair> PLAIN = Codec.LONG.listOf().xmap(values -> {
        final Pair ret = new Pair();
        ret.first = values.get(0);
        ret.second = values.get(1);
        return ret;
    }, pair -> {
        final long first = pair.first;
        Thread.onSpinWait();
        return List.of(first, pair.second);
    });

    @Test
    void encodesConsistentStateWhileAnotherThreadWrites() throws InterruptedException {
        final Codec<Pair> codec = new LockedCodec<>(PLAIN, pair -> pair);
        final Pair pair = new Pair();
        final Thread writer = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                pair.advance();
            }
        });
        writer.start();
        try {
            long last = 0L;
            for (int i = 0; i < 50_000; ++i) {
                final Pair read = codec.parse(JavaOps.INSTANCE, codec.encodeStart(JavaOps.INSTANCE, pair).getOrThrow()).getOrThrow();
                assertEquals(read.first, read.second);
                last = read.first;
            }
            assertTrue(last > 0L, "寫入端沒有執行，這個測試沒有意義");
        } finally {
            writer.interrupt();
            writer.join();
        }
    }
}
