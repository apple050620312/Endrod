package lightcone.world;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

@Timeout(30)
class SaveStepsTest {

    /** 每個字串是一位玩家，記錄他所在的區域；null 代表正在移動，不屬於任何區域。 */
    private static final class Server implements SaveSteps.World, SaveSteps.Players<String> {

        final List<LongArrayList> regions = new ArrayList<>();
        final Map<String, LongArrayList> players = new LinkedHashMap<>();
        final List<String> saved = new ArrayList<>();
        final List<LongArrayList> savedRegions = new ArrayList<>();
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        final Map<String, Runnable[]> waiting = new LinkedHashMap<>();
        final BlockingQueue<String> asked = new LinkedBlockingQueue<>();
        final AtomicBoolean closed = new AtomicBoolean();
        LongArrayList current;
        int parallel = 4;

        CompletableFuture<List<String>> start(final long limit) {
            final CompletableFuture<List<String>> result = new CompletableFuture<>();
            new Thread(() -> result.complete(new SaveSteps<>(this, this.closed::get, this.parallel, limit).run(List.of(this)))).start();
            return result;
        }

        /** 等到下一個送到區域的工作，不執行。 */
        Runnable next() throws InterruptedException {
            return this.tasks.poll(5L, TimeUnit.SECONDS);
        }

        LongArrayList region(final long... sections) {
            final LongArrayList region = new LongArrayList(sections);
            this.regions.add(region);
            return region;
        }

        @Override
        public List<LongArrayList> regions() {
            return this.regions.stream().map(LongArrayList::new).toList();
        }

        @Override
        public boolean isLoaded(final long section) {
            return this.regions.stream().anyMatch(region -> region.contains(section));
        }

        @Override
        public void run(final long section, final Runnable work, final Runnable unloaded) {
            this.tasks.add(() -> {
                if (this.regions.isEmpty()) {
                    unloaded.run();
                    return;
                }
                this.current = this.regions.stream().filter(region -> region.contains(section)).findFirst().orElseThrow();
                work.run();
                this.current = null;
            });
        }

        @Override
        public LongIterator current() {
            return this.current.iterator();
        }

        @Override
        public void save() {
            this.savedRegions.add(new LongArrayList(this.current));
            this.players.forEach((player, region) -> {
                if (region == this.current) {
                    this.saved.add(player);
                }
            });
        }

        @Override
        public List<String> online() {
            return List.copyOf(this.players.keySet());
        }

        @Override
        public boolean isSaved(final String player) {
            return this.saved.contains(player);
        }

        @Override
        public boolean run(final String player, final Runnable work, final Runnable left) {
            this.waiting.put(player, new Runnable[] {work, left});
            this.asked.add(player);
            return true;
        }

        @Override
        public void save(final String player) {
            this.saved.add(player);
        }
    }

    /** 世界卸載之後，排好的工作不會執行；完整存檔不可以一直等它。 */
    @Test
    void unloadedWorldIsSkipped() throws Exception {
        final Server server = new Server();
        server.region(1L, 2L);
        final CompletableFuture<List<String>> result = server.start(1000L);
        final Runnable task = server.next();
        server.regions.clear();
        task.run();
        assertEquals(List.of(), result.get(5L, TimeUnit.SECONDS));
        assertEquals(List.of(), server.savedRegions);
    }

    @Test
    void 排隊時合併的區域只存一次() throws Exception {
        final Server server = new Server();
        final LongArrayList first = server.region(1L, 2L);
        final LongArrayList second = server.region(3L, 4L);
        final CompletableFuture<List<String>> result = server.start(5000L);
        final Runnable a = server.next();
        final Runnable b = server.next();
        first.addAll(second);
        server.regions.remove(second);
        a.run();
        b.run();
        assertEquals(List.of(), result.get(5L, TimeUnit.SECONDS));
        assertEquals(List.of(new LongArrayList(new long[] {1L, 2L, 3L, 4L})), server.savedRegions);
    }

    @Test
    void 排隊時分割的區域兩邊都要存() throws Exception {
        final Server server = new Server();
        final LongArrayList first = server.region(1L, 2L);
        final CompletableFuture<List<String>> result = server.start(5000L);
        final Runnable a = server.next();
        first.rem(2L);
        server.region(2L);
        a.run();
        server.next().run();
        assertEquals(List.of(), result.get(5L, TimeUnit.SECONDS));
        assertEquals(List.of(new LongArrayList(new long[] {1L}), new LongArrayList(new long[] {2L})), server.savedRegions);
    }

    @Test
    void 途中換區域的玩家要補存() throws Exception {
        final Server server = new Server();
        final LongArrayList first = server.region(1L);
        final LongArrayList second = server.region(2L);
        server.players.put("留在原地", second);
        server.players.put("走進已經存過的區域", second);
        server.players.put("正在傳送", null);
        final CompletableFuture<List<String>> result = server.start(5000L);
        final Runnable a = server.next();
        final Runnable b = server.next();
        a.run();
        server.players.put("走進已經存過的區域", first);
        b.run();
        for (int i = 0; i < 2; i++) {
            final String player = server.asked.poll(5L, TimeUnit.SECONDS);
            server.waiting.get(player)[0].run();
        }
        assertEquals(List.of(), result.get(5L, TimeUnit.SECONDS));
        assertEquals(List.of("正在傳送", "留在原地", "走進已經存過的區域"), server.saved.stream().sorted().toList());
    }

    @Test
    void 補存時離線或一直沒有進入區域都不可以卡住() throws Exception {
        final Server server = new Server();
        server.region(1L);
        server.players.put("離線", null);
        server.players.put("沒有出現", null);
        final CompletableFuture<List<String>> result = server.start(300L);
        server.next().run();
        server.asked.poll(5L, TimeUnit.SECONDS);
        server.asked.poll(5L, TimeUnit.SECONDS);
        server.waiting.get("離線")[1].run();
        assertEquals(List.of("沒有出現"), result.get(5L, TimeUnit.SECONDS));
        assertEquals(List.of(), server.saved);
    }

    @Test
    void 同時存檔的區域不超過上限() throws Exception {
        final Server server = new Server();
        server.parallel = 2;
        server.region(1L);
        server.region(2L);
        server.region(3L);
        final CompletableFuture<List<String>> result = server.start(5000L);
        final Runnable first = server.next();
        final Runnable second = server.next();
        assertNull(server.tasks.poll(300L, TimeUnit.MILLISECONDS), "還沒有區域存完，第三個不可以開始");
        second.run();
        final Runnable third = server.next();
        assertEquals(1, server.savedRegions.size());
        third.run();
        assertFalse(result.isDone(), "第一個還沒存完");
        first.run();
        assertEquals(List.of(), result.get(5L, TimeUnit.SECONDS));
        assertEquals(3, server.savedRegions.size());
    }

    @Test
    void 等前面的區域時關閉伺服器也立刻放行() throws Exception {
        final Server server = new Server();
        server.parallel = 1;
        server.region(1L);
        server.region(2L);
        final CompletableFuture<List<String>> result = server.start(5000L);
        server.next();
        server.closed.set(true);
        assertNull(result.get(5L, TimeUnit.SECONDS));
    }

    @Test
    void 關閉伺服器時立刻放行() throws Exception {
        final Server server = new Server();
        server.region(1L);
        final CompletableFuture<List<String>> result = server.start(5000L);
        server.next();
        server.closed.set(true);
        assertNull(result.get(5L, TimeUnit.SECONDS));
    }
}
