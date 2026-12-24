package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;

class PlayerInboxTest {

    @Test
    void 依放入的順序執行而且只執行一次() {
        final PlayerInbox inbox = new PlayerInbox();
        final List<Integer> done = new ArrayList<>();
        for (int i = 0; i < 5; ++i) {
            final int value = i;
            assertTrue(inbox.offer(player -> done.add(value)));
        }
        inbox.drain(null);
        inbox.drain(null);
        assertEquals(List.of(0, 1, 2, 3, 4), done);
    }

    @Test
    void 登出時處理完剩下的並拒絕之後的() {
        final PlayerInbox inbox = new PlayerInbox();
        final List<String> done = new ArrayList<>();
        inbox.offer(player -> {
            done.add("a");
            inbox.offer(ignored -> done.add("b"));
        });
        inbox.close(null);
        assertEquals(List.of("a", "b"), done);
        assertFalse(inbox.offer(player -> done.add("c")));
        inbox.drain(null);
        assertEquals(List.of("a", "b"), done);
    }

    @Test
    void 登出時一直有新的也會結束() {
        final PlayerInbox inbox = new PlayerInbox();
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger refused = new AtomicInteger();
        final Consumer<ServerPlayer> again = new Consumer<>() {
            @Override
            public void accept(final ServerPlayer player) {
                done.incrementAndGet();
                if (!inbox.offer(this)) {
                    refused.incrementAndGet();
                }
            }
        };
        inbox.offer(again);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> inbox.close(null));
        assertEquals(1, refused.get());
        assertTrue(done.get() > 1);
        assertFalse(inbox.offer(again));
    }

    @Test
    void 其中一個失敗不影響其他的() {
        final PlayerInbox inbox = new PlayerInbox();
        final AtomicInteger done = new AtomicInteger();
        inbox.offer(player -> {
            throw new IllegalStateException("測試");
        });
        inbox.offer(player -> done.incrementAndGet());
        inbox.drain(null);
        assertEquals(1, done.get());
    }

    @Test
    void 同時放入與登出時接受的一定會執行() throws InterruptedException {
        for (int round = 0; round < 200; ++round) {
            final PlayerInbox inbox = new PlayerInbox();
            final AtomicInteger accepted = new AtomicInteger();
            final AtomicInteger done = new AtomicInteger();
            final Thread[] threads = new Thread[4];
            for (int t = 0; t < threads.length; ++t) {
                threads[t] = new Thread(() -> {
                    for (int i = 0; i < 200; ++i) {
                        if (inbox.offer(player -> done.incrementAndGet())) {
                            accepted.incrementAndGet();
                        }
                    }
                });
                threads[t].start();
            }
            inbox.drain(null);
            inbox.close(null);
            for (final Thread thread : threads) {
                thread.join();
            }
            assertEquals(accepted.get(), done.get());
        }
    }
}
