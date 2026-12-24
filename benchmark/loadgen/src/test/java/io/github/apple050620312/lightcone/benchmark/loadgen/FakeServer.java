package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * 協定 777 的假伺服器。封包編號刻意寫成數字，不引用 {@link Packets}，兩邊寫錯時才會對不起來。
 * 用戶端送來的每個封包都檢查長度與內容，問題記在 {@link #errors}。
 */
final class FakeServer implements AutoCloseable {
    enum Delivery { NORMAL, SPLIT, MERGED }

    /** 登入流程走到哪裡時改做別的事。 */
    enum Fault { NONE, NEVER_ANSWER, LOGIN_KICK, ENCRYPTION, CONFIG_KICK, CONFIG_TRANSFER, UNKNOWN_PACKET, TRUNCATED_KEEP_ALIVE }

    static final class Config {
        int threshold = -1;
        Delivery delivery = Delivery.NORMAL;
        Fault fault = Fault.NONE;
        String faultPlayer = "b0000";
        int chunks = 9;
        int viewDistance = 7;
    }

    record Move(long nanos, double x, double y, double z, float yaw, float pitch) {}

    private static final int CHUNK_BATCH = 25;

    final Config config;
    final List<String> errors = new CopyOnWriteArrayList<>();
    final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final ServerSocket listener;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    FakeServer(Config config) throws IOException {
        this.config = config;
        listener = new ServerSocket(0, 1024, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        Thread.ofVirtual().start(() -> {
            while (!closed) {
                try {
                    Socket socket = listener.accept();
                    sockets.add(socket);
                    Thread.ofVirtual().start(() -> new Session(socket).run());
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    int port() {
        return listener.getLocalPort();
    }

    @Override
    public void close() throws IOException {
        closed = true;
        listener.close();
        for (Socket socket : sockets) {
            socket.close();
        }
    }

    interface Body {
        void write(Out out) throws IOException;
    }

    static final class Out extends DataOutputStream {
        private final ByteArrayOutputStream bytes;

        Out() {
            this(new ByteArrayOutputStream());
        }

        private Out(ByteArrayOutputStream bytes) {
            super(bytes);
            this.bytes = bytes;
        }

        Out varInt(int value) throws IOException {
            for (; (value & ~0x7f) != 0; value >>>= 7) {
                writeByte(value | 0x80);
            }
            writeByte(value);
            return this;
        }

        Out string(String value) throws IOException {
            byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
            varInt(utf8.length).write(utf8);
            return this;
        }

        byte[] bytes() {
            return bytes.toByteArray();
        }
    }

    static final class In extends DataInputStream {
        In(byte[] data) {
            super(new ByteArrayInputStream(data));
        }

        int varInt() throws IOException {
            return FakeServer.varInt(this);
        }

        String string() throws IOException {
            return new String(readNBytes(varInt()), StandardCharsets.UTF_8);
        }

        UUID uuid() throws IOException {
            return new UUID(readLong(), readLong());
        }
    }

    private static int varInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.readUnsignedByte();
            value |= (b & 0x7f) << shift;
            if (b < 0x80) {
                return value;
            }
        }
        throw new IOException("VarInt 太長");
    }

    final class Session {
        final BlockingQueue<Integer> pongs = new LinkedBlockingQueue<>();
        final BlockingQueue<Long> keepAlives = new LinkedBlockingQueue<>();
        final BlockingQueue<double[]> accepted = new LinkedBlockingQueue<>();
        final BlockingQueue<Integer> other = new LinkedBlockingQueue<>();
        final List<Move> moves = new CopyOnWriteArrayList<>();
        /** 長時間測試不保存每個位置，只計數。 */
        volatile boolean keepMoves = true;
        volatile long moveCount;
        volatile boolean inPlay;
        volatile boolean ended;
        private volatile boolean configuring;
        private final Socket socket;
        private final Random random = new Random(1);
        private DataInputStream in;
        private OutputStream out;
        private boolean compressed;
        private String name = "?";

        Session(Socket socket) {
            this.socket = socket;
        }

        private void run() {
            try {
                socket.setTcpNoDelay(true);
                in = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream()));
                out = socket.getOutputStream();
                if (login() && configure()) {
                    enterPlay();
                    while (true) {
                        play(receive());
                    }
                }
            } catch (EOFException e) {
                // 用戶端正常關閉
            } catch (IOException e) {
                if (!closed && !socket.isClosed()) {
                    errors.add(name + " " + e);
                }
            } catch (RuntimeException e) {
                errors.add(name + " " + e);
            } finally {
                ended = true;
                try {
                    socket.close();
                } catch (IOException e) {
                    errors.add(e.toString());
                }
            }
        }

        private boolean faulty(Fault fault) {
            return config.fault == fault && name.equals(config.faultPlayer);
        }

        private boolean login() throws IOException {
            In intention = expect(receive(), 0x00);
            check(intention.varInt() == 777, "協定編號");
            check(intention.string().equals("127.0.0.1"), "位址");
            check(intention.readUnsignedShort() == port(), "連接埠");
            check(intention.varInt() == 2, "意圖");
            end(intention);
            In hello = expect(receive(), 0x00);
            name = hello.string();
            check(hello.uuid().equals(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))), "UUID");
            end(hello);
            sessions.put(name, this);
            if (faulty(Fault.NEVER_ANSWER)) {
                while (in.read() >= 0) { }
                return false;
            }
            if (faulty(Fault.LOGIN_KICK)) {
                send(0x00, o -> o.string("{\"text\":\"伺服器\",\"extra\":[{\"text\":\"已滿\"}]}"));
                return drain();
            }
            if (faulty(Fault.ENCRYPTION)) {
                send(0x01, o -> o.string("").varInt(0).varInt(0).writeBoolean(true));
                return drain();
            }
            if (config.threshold >= 0) {
                send(0x03, o -> o.varInt(config.threshold));
                compressed = true;
            }
            send(0x04, o -> o.varInt(300).string("test:query").write(new byte[40]));
            In answer = expect(receive(), 0x02);
            check(answer.varInt() == 300 && !answer.readBoolean(), "自訂查詢");
            end(answer);
            send(0x05, o -> o.string("test:cookie"));
            In cookie = expect(receive(), 0x04);
            check(cookie.string().equals("test:cookie") && !cookie.readBoolean(), "cookie");
            end(cookie);
            send(0x02, o -> {
                o.write(new byte[16]);
                o.string(name).varInt(0);
                o.write(new byte[16]);
            });
            end(expect(receive(), 0x03));
            return true;
        }

        private boolean configure() throws IOException {
            In info = expect(receive(), 0x00);
            info.string();
            check(info.readByte() == config.viewDistance, "視距");
            check(info.varInt() == 0 && info.readBoolean(), "聊天設定");
            info.readByte();
            check(info.varInt() == 1, "慣用手");
            info.readBoolean();
            info.readBoolean();
            check(info.varInt() == 0, "粒子");
            end(info);
            return configurationTasks();
        }

        private boolean configurationTasks() throws IOException {
            if (faulty(Fault.CONFIG_KICK)) {
                send(0x02, o -> {
                    o.writeByte(8);
                    o.writeUTF("設定階段踢出");
                });
                return drain();
            }
            if (faulty(Fault.CONFIG_TRANSFER)) {
                send(0x0c, o -> o.string("192.0.2.1").varInt(25565));
                return drain();
            }
            Out batch = new Out();
            frame(batch, 0x01, o -> o.string("minecraft:brand").string("fake"));
            frame(batch, 0x0d, o -> o.varInt(1).string("minecraft:vanilla"));
            frame(batch, 0x0f, o -> o.varInt(1).string("minecraft").string("core").string("26.3"));
            deliver(batch);
            In packs = expect(receive(), 0x07);
            check(packs.varInt() == 1 && packs.string().equals("minecraft") && packs.string().equals("core")
                && packs.string().equals("26.3"), "資料包");
            end(packs);
            batch = new Out();
            for (int i = 0; i < 10; i++) {
                frame(batch, 0x07, o -> o.write(noise(3000)));
            }
            frame(batch, 0x0e, o -> o.write(noise(20_000)));
            frame(batch, 0x04, o -> o.writeLong(-5));
            frame(batch, 0x05, o -> o.writeInt(-6));
            frame(batch, 0x00, o -> o.string("a:b"));
            frame(batch, 0x09, o -> {
                o.write(new byte[16]);
                o.string("http://127.0.0.1/pack").string("").writeBoolean(true);
                o.writeBoolean(false);
            });
            frame(batch, 0x14, o -> o.string("規範"));
            deliver(batch);
            check(expect(receive(), 0x04).readLong() == -5, "設定階段 keep alive");
            check(expect(receive(), 0x05).readInt() == -6, "設定階段 ping");
            check(expect(receive(), 0x01).string().equals("a:b"), "設定階段 cookie");
            for (int status : new int[] {3, 0}) {
                In pack = expect(receive(), 0x06);
                pack.uuid();
                check(pack.varInt() == status, "材質包狀態");
                end(pack);
            }
            end(expect(receive(), 0x09));
            send(0x03, o -> { });
            end(expect(receive(), 0x03));
            return true;
        }

        private void enterPlay() throws IOException {
            inPlay = true;
            configuring = false;
            Out batch = new Out();
            frame(batch, 0x32, o -> o.write(noise(200)));
            position(batch, 1, 100 + index(), 64, -8, 90, 10, 0);
            byte[] chunk = noise(20_000);
            for (int left = config.chunks; left > 0; left -= CHUNK_BATCH) {
                int count = Math.min(left, CHUNK_BATCH);
                frame(batch, 0x0c, o -> { });
                for (int i = 0; i < count; i++) {
                    frame(batch, 0x2e, o -> o.write(chunk));
                }
                frame(batch, 0x0b, o -> o.varInt(count));
                if (left > CHUNK_BATCH) {
                    deliver(batch);
                    batch = new Out();
                }
            }
            if (faulty(Fault.UNKNOWN_PACKET)) {
                frame(batch, 0x90, o -> o.write(noise(10)));
            }
            if (faulty(Fault.TRUNCATED_KEEP_ALIVE)) {
                frame(batch, 0x2d, o -> o.writeInt(1));
            }
            deliver(batch);
        }

        int index() {
            return Integer.parseInt(name.substring(1));
        }

        private void play(byte[] packet) throws IOException {
            In data = new In(packet);
            int id = data.varInt();
            if (configuring && id != 0x10) {
                return;
            }
            switch (id) {
                case 0x00 -> accepted.add(new double[] {data.varInt(), data.readDouble(), data.readDouble(),
                    data.readDouble(), data.readFloat(), data.readFloat()});
                case 0x0b -> {
                    check(data.readFloat() > 0, "區塊速度");
                    other.add(id);
                }
                case 0x0c -> {
                    check(data.varInt() == 0, "重生");
                    other.add(id);
                }
                case 0x0d -> { }
                case 0x10 -> {
                    end(data);
                    if (configurationTasks()) {
                        enterPlay();
                    }
                    return;
                }
                case 0x15 -> {
                    data.string();
                    check(!data.readBoolean(), "cookie");
                    other.add(id);
                }
                case 0x1c -> keepAlives.add(data.readLong());
                case 0x1f -> {
                    Move move = new Move(System.nanoTime(), data.readDouble(), data.readDouble(), data.readDouble(),
                        data.readFloat(), data.readFloat());
                    check(data.readUnsignedByte() == 1, "移動旗標");
                    moveCount++;
                    if (keepMoves) {
                        moves.add(move);
                    }
                }
                case 0x2c -> other.add(id);
                case 0x2d -> pongs.add(data.readInt());
                case 0x32 -> {
                    data.uuid();
                    data.varInt();
                    other.add(id);
                }
                default -> check(false, "多餘的封包 " + id);
            }
            end(data);
        }

        private In expect(byte[] packet, int id) throws IOException {
            In data = new In(packet);
            int actual = data.varInt();
            if (actual != id) {
                throw new IOException("預期封包 " + id + "，收到 " + actual);
            }
            return data;
        }

        private void end(In data) throws IOException {
            check(data.read() < 0, "封包有多餘內容");
        }

        private void check(boolean ok, String what) {
            if (!ok) {
                errors.add(name + " " + what);
            }
        }

        private boolean drain() throws IOException {
            while (in.read() >= 0) { }
            return false;
        }

        private byte[] receive() throws IOException {
            byte[] data = new byte[varInt(in)];
            in.readFully(data);
            if (!compressed) {
                return data;
            }
            In frame = new In(data);
            int length = frame.varInt();
            byte[] rest = frame.readAllBytes();
            if (length == 0) {
                check(rest.length < config.threshold, "應該壓縮的封包沒有壓縮");
                return rest;
            }
            check(length >= config.threshold, "不該壓縮的封包被壓縮");
            byte[] inflated = new InflaterInputStream(new ByteArrayInputStream(rest)).readAllBytes();
            check(inflated.length == length, "壓縮前長度");
            return inflated;
        }

        private byte[] noise(int length) {
            byte[] data = new byte[length];
            random.nextBytes(data);
            return data;
        }

        void frame(Out target, int id, Body body) throws IOException {
            Out content = new Out().varInt(id);
            body.write(content);
            byte[] data = content.bytes();
            if (compressed) {
                Out wrapped = new Out();
                if (data.length >= config.threshold) {
                    wrapped.varInt(data.length);
                    try (DeflaterOutputStream deflater = new DeflaterOutputStream(wrapped)) {
                        deflater.write(data);
                    }
                } else {
                    wrapped.varInt(0).write(data);
                }
                data = wrapped.bytes();
            }
            target.varInt(data.length).write(data);
        }

        void send(int id, Body body) throws IOException {
            Out batch = new Out();
            frame(batch, id, body);
            deliver(batch);
        }

        synchronized void deliver(Out batch) throws IOException {
            byte[] data = batch.bytes();
            if (config.delivery == Delivery.SPLIT) {
                // 只有開頭逐位元組送，大量資料用較大的隨機長度
                for (int at = 0; at < data.length; ) {
                    int n = Math.min(data.length - at, at < 200 ? 1 : 1 + random.nextInt(1500));
                    out.write(data, at, n);
                    at += n;
                }
            } else {
                out.write(data);
            }
        }

        void sendQuietly(int id, Body body) {
            try {
                send(id, body);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        void position(Out target, int id, double x, double y, double z, float yaw, float pitch, int relative)
            throws IOException {
            frame(target, 0x49, o -> {
                o.varInt(id);
                for (double value : new double[] {x, y, z, 0.1, -0.2, 0.3}) {
                    o.writeDouble(value);
                }
                o.writeFloat(yaw);
                o.writeFloat(pitch);
                o.writeInt(relative);
            });
        }

        void teleport(int id, double x, double y, double z, int relative) throws IOException {
            Out batch = new Out();
            position(batch, id, x, y, z, 45, 5, relative);
            deliver(batch);
        }

        void reconfigure() throws IOException {
            configuring = true;
            send(0x78, o -> { });
        }

        /** 踢出訊息用 NBT 複合標籤，含巢狀清單。 */
        void kick(String text) throws IOException {
            send(0x20, o -> {
                o.writeByte(10);
                o.writeByte(8);
                o.writeUTF("text");
                o.writeUTF(text);
                o.writeByte(1);
                o.writeUTF("bold");
                o.writeByte(1);
                o.writeByte(9);
                o.writeUTF("extra");
                o.writeByte(8);
                o.writeInt(1);
                o.writeUTF("！");
                o.writeByte(0);
            });
        }

        void drop(boolean reset) throws IOException {
            if (reset) {
                socket.setSoLinger(true, 0);
            }
            socket.close();
        }

        <T> T take(BlockingQueue<T> queue) throws InterruptedException {
            T value = queue.poll(10, TimeUnit.SECONDS);
            if (value == null) {
                throw new AssertionError(name + " 等不到回覆，錯誤：" + errors);
            }
            return value;
        }
    }
}
