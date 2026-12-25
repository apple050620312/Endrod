package lightcone.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.netty.channel.Channel;
import io.netty.channel.EventLoop;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

/**
 * 有些外掛把連線換成自己的類別，在送出封包的執行緒上執行監聽器。監聽器可能把別的玩家傳送到別的區域，所以追蹤收集的封包
 * 送出之前，每位玩家都要已經放掉，每個連線的順序也都要已經排好。
 */
@Timeout(60)
class PacketListenerReleaseTest {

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

    private static final ClassLoader CORE = PacketListenerReleaseTest.class.getClassLoader();
    private static final ClassLoader PLUGIN = new ClassLoader(CORE) {};
    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ConnectionBatchTest.configuration();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static void put(final Object on, final Class<?> type, final String name, final Object value) throws Exception {
        unsafe.putObject(on, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }

    /** @param network 收到交給網路執行緒的每一件工作 */
    private static Connection connection(final ClassLoader owner, final Consumer<Runnable> network, final List<Integer> written) {
        final Object loop = Proxy.newProxyInstance(owner, new Class<?>[] {EventLoop.class}, (proxy, method, args) -> switch (method.getName()) {
            case "inEventLoop" -> false;
            case "execute" -> {
                network.accept((Runnable)args[0]);
                yield null;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
        final Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.channel = (Channel)Proxy.newProxyInstance(owner, new Class<?>[] {Channel.class}, (proxy, method, args) -> switch (method.getName()) {
            case "isOpen" -> true;
            case "eventLoop" -> loop;
            case "voidPromise" -> null;
            case "write", "writeAndFlush" -> {
                written.add(((Numbered)args[0]).number());
                yield null;
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
        connection.preparing = false;
        return connection;
    }

    private static ServerPlayer player(final Connection connection) throws Exception {
        final ServerGamePacketListenerImpl listener = (ServerGamePacketListenerImpl)unsafe.allocateInstance(ServerGamePacketListenerImpl.class);
        put(listener, ServerCommonPacketListenerImpl.class, "connection", connection);
        final ServerPlayer player = (ServerPlayer)unsafe.allocateInstance(ServerPlayer.class);
        player.connection = listener;
        player.lightcone$viewer = (Viewer)unsafe.allocateInstance(Viewer.class);
        return player;
    }

    /** 模擬追蹤途中：每位玩家都收集了封包。 */
    private static TrackerPass collecting(final ServerPlayer... players) throws Exception {
        final TrackerPass pass = new TrackerPass("測試");
        put(pass, TrackerPass.class, "players", players);
        unsafe.putBoolean(pass, unsafe.objectFieldOffset(TrackerPass.class.getDeclaredField("filtered")), true);
        for (int i = 0; i < players.length; i++) {
            players[i].connection.connection.lightcone$openBatch();
            players[i].connection.connection.send(new Numbered(i * 10 + 1));
            players[i].connection.connection.send(new Numbered(i * 10 + 2));
        }
        return pass;
    }

    @Test
    void 監聽器執行前就放掉所有玩家並排好順序() throws Exception {
        final List<Integer> first = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> second = Collections.synchronizedList(new ArrayList<>());
        final TrackerPass[] pass = {null};
        final ServerPlayer[] players = new ServerPlayer[2];
        final List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        final Connection other = connection(CORE, Runnable::run, second);
        final Connection intercepted = connection(PLUGIN, task -> {
            try {
                assertFalse(pass[0].isFiltered());
                Arrays.stream(players).forEach(player -> assertNull(player.lightcone$viewer));
                final Thread region = new Thread(() -> other.send(new Numbered(99))); // 監聽器把第二位玩家傳送到別的區域
                region.start();
                region.join();
            } catch (final Throwable thrown) {
                failures.add(thrown);
            }
            task.run();
        }, first);
        players[0] = player(intercepted);
        players[1] = player(other);
        pass[0] = collecting(players);
        assertEquals(List.of(), first);
        pass[0].end();
        assertEquals(List.of(), failures);
        assertEquals(List.of(1, 2), first);
        assertEquals(List.of(11, 12, 99, 99), second);
    }

    /** 沒有外掛接管時，一位玩家的封包仍然合併成一件工作。 */
    @Test
    void 沒有外掛接管時合併成一件工作() throws Exception {
        final List<Integer> written = new ArrayList<>();
        final int[] tasks = {0};
        collecting(player(connection(CORE, task -> {
            tasks[0]++;
            task.run();
        }, written))).end();
        assertEquals(List.of(1, 2), written);
        assertEquals(1, tasks[0]);
    }
}
