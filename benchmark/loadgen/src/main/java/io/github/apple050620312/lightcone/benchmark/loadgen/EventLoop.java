package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Inflater;

/** 一條執行緒處理多個 bot 的收發、移動與統計。公開的方法可以從任何執行緒呼叫。 */
final class EventLoop implements Runnable {
    /** 事件迴圈執行緒會呼叫這些方法，實作端要自行切換執行緒。 */
    interface Listener {
        void joined(int bot, long t, double joinMs);

        void joinFailed(int bot, String reason);

        void left(int bot, long t, LeaveCause cause, String detail);

        void pathApplied(int seq);

        void bucket(int seq, int bucket, long t, List<Sample> samples);

        void allClosed(int seq, int count);

        void crashed(EventLoop loop, Throwable cause);
    }

    /** 一個 bot 在一格內的統計。{@code nanos} 是該格內保持連線的時間。 */
    record Sample(int bot, long moves, long nanos, long packetsIn, long bytesIn, long bytesOut) {}

    static final long TICK_NANOS = 50_000_000;
    private static final long MS = 1_000_000;
    /** 落後太多就放棄補送，只補短暫的延遲。 */
    private static final long MAX_LAG_NANOS = 10 * TICK_NANOS;
    private static final long HOUSEKEEPING_NANOS = 250 * MS;
    private static final long CLOSE_GRACE_NANOS = 3000 * MS;
    private static final int READS_PER_EVENT = 4;

    private final Clock clock;
    private final int port;
    private final Timeouts timeouts;
    private final Listener listener;
    private final InetAddress loopback;
    private final Selector selector;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final ByteBuffer readBuffer = ByteBuffer.allocateDirect(256 * 1024);
    private final PacketWriter writer = new PacketWriter();
    private final Inflater inflater = new Inflater();

    private final List<Bot> bots = new ArrayList<>();
    private int nextConnect;
    private long nextTickAt = Long.MAX_VALUE;
    private long housekeepingAt;
    private long now;

    private int measureSeq;
    private int bucket;
    private int buckets;
    private boolean baselineTaken;
    private long boundaryAt = Long.MAX_VALUE;
    private long lastBoundary;

    private int closeSeq;
    private int leaving;
    private int leavingTotal;
    private boolean stopped;

    /** 可調整的等待時間，測試會縮短。 */
    record Timeouts(long joinMs, long idleMs) {
        /** 契約給最後一個 bot 60 秒，留 5 秒讓錯誤能在期限內送出。30 秒沒有資料就斷線是原版用戶端的行為。 */
        static final Timeouts DEFAULT = new Timeouts(55_000, 30_000);
    }

    EventLoop(Clock clock, int port, Timeouts timeouts, Listener listener) throws IOException {
        this.clock = clock;
        this.port = port;
        this.timeouts = timeouts;
        this.listener = listener;
        this.loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        this.selector = Selector.open();
        this.housekeepingAt = System.nanoTime();
    }

    /** 連線 {@code first}、{@code first + stride}……到 {@code count} 之前的 bot。 */
    void join(int first, int stride, int count, long startNanos, int intervalMs, int viewDistance) {
        execute(() -> {
            for (int i = first; i < count; i += stride) {
                Bot bot = new Bot(i, viewDistance, writer, inflater);
                bot.connectAt = startNanos + i * (long) intervalMs * MS;
                bots.add(bot);
            }
        });
    }

    void path(int seq, Movement movement) {
        execute(() -> {
            bots.forEach(bot -> bot.move(movement));
            listener.pathApplied(seq);
        });
    }

    void measure(int seq, long startNanos, int bucketCount) {
        execute(() -> {
            measureSeq = seq;
            bucket = 0;
            buckets = bucketCount;
            baselineTaken = false;
            boundaryAt = startNanos;
        });
    }

    /** 中斷量測並關閉所有連線。重複呼叫時以最後一個 {@code seq} 回報。 */
    void closeAll(int seq) {
        execute(() -> {
            boundaryAt = Long.MAX_VALUE;
            closeSeq = 0;
            nextConnect = bots.size();
            for (Bot bot : bots) {
                if (bot.joined && bot.phase.compareTo(Bot.Phase.CLOSING) < 0) {
                    beginLeave(bot);
                } else if (!bot.joined) {
                    dispose(bot);
                }
            }
            closeSeq = seq;
            reportClosed();
        });
    }

    void stop() {
        execute(() -> stopped = true);
    }

    private void execute(Runnable task) {
        tasks.add(task);
        selector.wakeup();
    }

    @Override
    public void run() {
        try {
            while (!stopped) {
                now = System.nanoTime();
                for (Runnable task; (task = tasks.poll()) != null; ) {
                    task.run();
                }
                connectDue();
                tickDue();
                measureDue();
                housekeeping();
                selector.select(this::ready, waitMs());
            }
        } catch (Throwable e) {
            listener.crashed(this, e);
        } finally {
            bots.forEach(this::dispose);
            writer.close();
            inflater.end();
            try {
                selector.close();
            } catch (IOException _) {
                // 程式即將結束，不影響結果
            }
        }
    }

    private long waitMs() {
        long wake = Math.min(Math.min(nextTickAt, boundaryAt), housekeepingAt);
        if (nextConnect < bots.size()) {
            wake = Math.min(wake, bots.get(nextConnect).connectAt);
        }
        // select(0) 會無限等待，所以至少等 1 毫秒
        return tasks.isEmpty() ? Math.max(1, Math.ceilDiv(wake - System.nanoTime(), MS)) : 1;
    }

    private void connectDue() {
        while (nextConnect < bots.size() && bots.get(nextConnect).connectAt <= now) {
            Bot bot = bots.get(nextConnect++);
            guard(bot, () -> {
                bot.connectAt = bot.lastReadAt = System.nanoTime();
                bot.phase = Bot.Phase.CONNECTING;
                bot.channel = SocketChannel.open();
                bot.channel.configureBlocking(false);
                bot.channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
                bot.key = bot.channel.register(selector, SelectionKey.OP_CONNECT, bot);
                if (bot.channel.connect(new InetSocketAddress(loopback, port))) {
                    connected(bot);
                }
            });
        }
    }

    private void connected(Bot bot) throws IOException, ProtocolException {
        bot.key.interestOps(SelectionKey.OP_READ);
        bot.startLogin(port);
    }

    private void tickDue() {
        if (now < nextTickAt) {
            return;
        }
        nextTickAt = Long.MAX_VALUE;
        for (Bot bot : bots) {
            if (!bot.ticking()) {
                continue;
            }
            if (now - bot.nextTickAt > MAX_LAG_NANOS) {
                bot.nextTickAt += (now - bot.nextTickAt) / TICK_NANOS * TICK_NANOS;
            }
            while (bot.ticking() && bot.nextTickAt <= now) {
                guard(bot, bot::tick);
                bot.nextTickAt += TICK_NANOS;
            }
            if (bot.ticking()) {
                nextTickAt = Math.min(nextTickAt, bot.nextTickAt);
            }
        }
    }

    private void measureDue() {
        while (now >= boundaryAt) {
            if (baselineTaken) {
                List<Sample> samples = new ArrayList<>(bots.size());
                for (Bot bot : bots) {
                    long until = bot.phase == Bot.Phase.CLOSED ? Math.clamp(bot.leftAt, lastBoundary, now) : now;
                    samples.add(new Sample(bot.index, bot.moves - bot.baseMoves, until - lastBoundary,
                        bot.decoder.packets - bot.basePackets, bot.bytesIn - bot.baseBytesIn,
                        bot.bytesOut - bot.baseBytesOut));
                }
                listener.bucket(measureSeq, bucket++, clock.tAt(now), samples);
            }
            baselineTaken = true;
            lastBoundary = now;
            for (Bot bot : bots) {
                bot.baseMoves = bot.moves;
                bot.basePackets = bot.decoder.packets;
                bot.baseBytesIn = bot.bytesIn;
                bot.baseBytesOut = bot.bytesOut;
            }
            boundaryAt = bucket == buckets ? Long.MAX_VALUE : boundaryAt + Command.BUCKET_MS * MS;
        }
    }

    private void housekeeping() {
        if (now < housekeepingAt) {
            return;
        }
        housekeepingAt = now + HOUSEKEEPING_NANOS;
        for (Bot bot : bots) {
            switch (bot.phase) {
                case WAITING, CLOSED -> { }
                case CLOSING -> {
                    if (now >= bot.closeDeadline) {
                        finishLeave(bot);
                    }
                }
                default -> {
                    if (!bot.joined && now - bot.connectAt > timeouts.joinMs * MS) {
                        lost(bot, LeaveCause.CONNECTION_LOST, "登入逾時，停在 " + bot.phase);
                    } else if (now - bot.lastReadAt > timeouts.idleMs * MS) {
                        lost(bot, LeaveCause.CONNECTION_LOST, timeouts.idleMs / 1000 + " 秒沒有收到伺服器的資料");
                    } else {
                        bot.decoder.trim();
                    }
                }
            }
        }
    }

    private void ready(SelectionKey key) {
        Bot bot = (Bot) key.attachment();
        guard(bot, () -> {
            if (key.isValid() && key.isConnectable()) {
                bot.channel.finishConnect();
                connected(bot);
            }
            if (key.isValid() && key.isWritable()) {
                bot.writable();
            }
            if (key.isValid() && key.isReadable()) {
                read(bot);
            }
        });
    }

    private void read(Bot bot) throws IOException, ProtocolException {
        for (int i = 0; i < READS_PER_EVENT; i++) {
            readBuffer.clear();
            int n = bot.channel.read(readBuffer);
            if (n < 0) {
                if (bot.phase == Bot.Phase.CLOSING) {
                    finishLeave(bot);
                } else {
                    lost(bot, LeaveCause.CONNECTION_LOST, "伺服器關閉連線");
                }
                return;
            }
            if (n == 0) {
                return;
            }
            if (bot.phase != Bot.Phase.CLOSING) {
                bot.lastReadAt = System.nanoTime();
                bot.bytesIn += n;
                boolean wasTicking = bot.ticking();
                boolean wasJoined = bot.joined;
                bot.decoder.feed(readBuffer.flip());
                bot.flush();
                if (!wasTicking && bot.ticking()) {
                    startTicking(bot);
                }
                if (!wasJoined && bot.joined) {
                    listener.joined(bot.index, clock.t(), (System.nanoTime() - bot.connectAt) / 1e6);
                }
            }
            if (n < readBuffer.capacity()) {
                return;
            }
        }
    }

    /** 依編號把 bot 分散在 50 毫秒內，避免同時送出。 */
    private void startTicking(Bot bot) {
        long phase = bot.index * 31L % 50 * MS;
        bot.nextTickAt = Math.ceilDiv(System.nanoTime() - phase, TICK_NANOS) * TICK_NANOS + phase;
        nextTickAt = Math.min(nextTickAt, bot.nextTickAt);
    }

    private interface Action {
        void run() throws IOException, ProtocolException;
    }

    /** 單一 bot 的錯誤只結束該 bot，不影響同一條執行緒的其他 bot。 */
    private void guard(Bot bot, Action action) {
        try {
            action.run();
        } catch (Bot.KickedException e) {
            lost(bot, LeaveCause.KICKED, e.getMessage());
        } catch (IOException e) {
            if (bot.phase == Bot.Phase.CLOSING) {
                finishLeave(bot);
            } else {
                lost(bot, LeaveCause.CONNECTION_LOST, e.toString());
            }
        } catch (ProtocolException e) {
            lost(bot, LeaveCause.CLIENT_ERROR, e.getMessage());
        } catch (RuntimeException e) {
            lost(bot, LeaveCause.CLIENT_ERROR, e.toString());
        }
    }

    private void lost(Bot bot, LeaveCause cause, String detail) {
        // 例外可能發生在封包組到一半時，剩下的內容不能留給下一個 bot
        writer.take();
        dispose(bot);
        if (bot.joined) {
            listener.left(bot.index, clock.tAt(bot.leftAt), cause, detail);
        } else {
            listener.joinFailed(bot.index, cause.id + "：" + detail);
        }
    }

    /** 先關閉寫入端並等伺服器收尾，避免留下未讀資料而變成連線重設。 */
    private void beginLeave(Bot bot) {
        bot.phase = Bot.Phase.CLOSING;
        bot.leftAt = now;
        bot.closeDeadline = now + CLOSE_GRACE_NANOS;
        leaving++;
        leavingTotal++;
        try {
            bot.key.interestOps(SelectionKey.OP_READ);
            bot.channel.shutdownOutput();
        } catch (IOException _) {
            finishLeave(bot);
        }
    }

    private void finishLeave(Bot bot) {
        long leftAt = bot.leftAt;
        dispose(bot);
        leaving--;
        listener.left(bot.index, clock.tAt(leftAt), LeaveCause.COMMAND, null);
        reportClosed();
    }

    private void reportClosed() {
        if (closeSeq != 0 && leaving == 0) {
            listener.allClosed(closeSeq, leavingTotal);
            closeSeq = 0;
        }
    }

    private void dispose(Bot bot) {
        if (bot.phase == Bot.Phase.CLOSED) {
            return;
        }
        bot.phase = Bot.Phase.CLOSED;
        bot.leftAt = System.nanoTime();
        if (bot.channel != null) {
            try {
                bot.channel.close();
            } catch (IOException _) {
                // 連線已經不能用，關閉失敗不影響結果
            }
        }
    }
}
