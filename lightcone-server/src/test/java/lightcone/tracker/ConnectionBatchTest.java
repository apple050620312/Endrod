package lightcone.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 玩家在追蹤途中換到別的區域時，兩個區域的執行緒會先後接觸同一個連線。 */
@Timeout(60)
public class ConnectionBatchTest {

    private record Numbered(int number) implements Packet<PacketListener> {
        @Override
        public PacketType<? extends Packet<PacketListener>> type() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void handle(final PacketListener listener) {
            throw new UnsupportedOperationException();
        }
    }

    private final List<Integer> written = Collections.synchronizedList(new ArrayList<>());
    private final EventLoopGroup group = new DefaultEventLoopGroup(1);
    private final ExecutorService oldRegion = Executors.newSingleThreadExecutor();
    private Connection connection;

    /** Connection 載入時會讀取全域設定。 */
    @BeforeAll
    public static void configuration() throws ReflectiveOperationException {
        if (GlobalConfiguration.get() != null) {
            return;
        }
        final Constructor<GlobalConfiguration> constructor = GlobalConfiguration.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        final GlobalConfiguration configuration = constructor.newInstance();
        configuration.misc = configuration.new Misc();
        configuration.packetLimiter = configuration.new PacketLimiter();
        final Method set = GlobalConfiguration.class.getDeclaredMethod("set", GlobalConfiguration.class);
        set.setAccessible(true);
        set.invoke(null, configuration);
    }

    @BeforeEach
    void connect() throws InterruptedException {
        final LocalAddress address = new LocalAddress("lightcone-batch-" + System.nanoTime());
        new ServerBootstrap().group(this.group).channel(LocalServerChannel.class).childHandler(new ChannelInboundHandlerAdapter()).bind(address).sync();
        final Channel channel = new Bootstrap().group(this.group).channel(LocalChannel.class).handler(new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) {
                ConnectionBatchTest.this.written.add(((Numbered)message).number());
                if (!promise.isVoid()) {
                    promise.setSuccess();
                }
            }
        }).connect(address).sync().channel();
        this.connection = new Connection(PacketFlow.SERVERBOUND);
        this.connection.channel = channel;
        this.connection.preparing = false;
    }

    @AfterEach
    void close() {
        this.oldRegion.shutdownNow();
        this.group.shutdownGracefully();
    }

    private void onOldRegion(final Runnable task) throws Exception {
        this.oldRegion.submit(task).get();
    }

    private void send(final int... numbers) {
        for (final int number : numbers) {
            this.connection.send(new Numbered(number));
        }
    }

    private void assertWritten(final Integer... numbers) throws InterruptedException {
        // 送出時可能再排一次工作，所以等兩輪。
        this.group.next().submit(() -> {}).sync();
        this.group.next().submit(() -> {}).sync();
        assertEquals(List.of(numbers), List.copyOf(this.written));
    }

    @Test
    void 收集的封包在關閉時才依序送出() throws Exception {
        this.connection.lightcone$openBatch();
        this.send(1, 2, 3);
        this.assertWritten();
        this.connection.lightcone$closeBatch();
        this.assertWritten(1, 2, 3);
        this.connection.lightcone$closeBatch();
        this.send(4);
        this.assertWritten(1, 2, 3, 4);
    }

    /** ProtocolLib 這類外掛把連線換成自己的類別，從交給網路執行緒的工作裡找出封包。合併成一個工作的話，它會漏看。 */
    @Test
    void 外掛接管的連線每個封包都分開送出() throws Exception {
        final Channel channel = this.connection.channel;
        final int[] tasks = {0};
        final ClassLoader plugin = new ClassLoader(ConnectionBatchTest.class.getClassLoader()) {};
        final Object loop = Proxy.newProxyInstance(plugin, new Class<?>[] {EventLoop.class}, (proxy, method, args) -> {
            if (method.getName().equals("execute")) {
                tasks[0]++;
            }
            return method.invoke(channel.eventLoop(), args);
        });
        this.connection.channel = (Channel)Proxy.newProxyInstance(plugin, new Class<?>[] {Channel.class},
            (proxy, method, args) -> method.getName().equals("eventLoop") ? loop : method.invoke(channel, args));
        this.connection.lightcone$openBatch();
        this.send(1, 2, 3);
        assertEquals(0, tasks[0]);
        this.connection.lightcone$closeBatch();
        assertEquals(3, tasks[0]);
        this.assertWritten(1, 2, 3);
        this.send(4);
        assertEquals(4, tasks[0]);
        this.assertWritten(1, 2, 3, 4);
    }

    @Test
    void 排好之後別的執行緒送出的封包排在後面() throws Exception {
        this.connection.lightcone$openBatch();
        this.send(1, 2);
        assertTrue(this.connection.lightcone$queueBatch());
        this.assertWritten(); // 還沒有送出
        this.onOldRegion(() -> this.send(3));
        this.connection.lightcone$flushBatch();
        this.assertWritten(1, 2, 3);
        assertFalse(this.connection.lightcone$queueBatch());
    }

    @Test
    void 舊區域不能關閉新區域正在收集的批次() throws Exception {
        this.onOldRegion(() -> {
            this.connection.lightcone$openBatch();
            this.send(1, 2);
            this.connection.lightcone$closeBatch();
        });
        this.connection.lightcone$openBatch();
        this.send(3);
        this.onOldRegion(this.connection::lightcone$closeBatch);
        this.assertWritten(1, 2);
        this.send(4);
        this.connection.lightcone$closeBatch();
        this.assertWritten(1, 2, 3, 4);
    }

    @Test
    void 不能蓋掉別的執行緒正在收集的批次() throws Exception {
        this.onOldRegion(() -> {
            this.connection.lightcone$openBatch();
            this.send(1);
        });
        this.connection.lightcone$openBatch();
        this.connection.lightcone$closeBatch();
        this.assertWritten();
        this.onOldRegion(() -> {
            this.send(2);
            this.connection.lightcone$closeBatch();
        });
        this.assertWritten(1, 2);
    }

    @Test
    void 自己沒有關閉的批次在重新開啟時送出() throws Exception {
        this.connection.lightcone$openBatch();
        this.send(1);
        this.connection.lightcone$openBatch();
        this.send(2);
        this.connection.lightcone$closeBatch();
        this.assertWritten(1, 2);
    }

    /** 關閉的時機隨機落在收集途中，重複多次確認沒有錯序或遺失。 */
    @Test
    void 舊區域同時關閉時不會錯序或遺失() throws Exception {
        final int rounds = 2000;
        final int packets = 300;
        final Integer[] expected = IntStream.range(0, packets).boxed().toArray(Integer[]::new);
        final CyclicBarrier start = new CyclicBarrier(2);
        final Future<?> stale = this.oldRegion.submit(() -> {
            final Random random = new Random(1);
            for (int round = 0; round < rounds; ++round) {
                start.await();
                for (int spin = random.nextInt(3000); spin > 0; --spin) {
                    Thread.onSpinWait();
                }
                this.connection.lightcone$closeBatch();
                start.await();
            }
            return null;
        });
        for (int round = 0; round < rounds; ++round) {
            this.written.clear();
            this.connection.lightcone$openBatch();
            start.await();
            for (int i = 0; i < packets; ++i) {
                this.send(i);
                Thread.onSpinWait();
            }
            this.connection.lightcone$closeBatch();
            start.await();
            this.assertWritten(expected);
        }
        stale.get();
    }
}
