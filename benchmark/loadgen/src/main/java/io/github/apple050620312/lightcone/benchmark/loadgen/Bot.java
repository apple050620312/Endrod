package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.Inflater;

/** 一個 bot 的連線與協定狀態。只由所屬的事件迴圈執行緒存取。 */
final class Bot implements FrameDecoder.Handler {
    enum Phase { WAITING, CONNECTING, LOGIN, CONFIG, PLAY, CLOSING, CLOSED }

    /** 伺服器踢人時中斷處理用。 */
    static final class KickedException extends RuntimeException {
        KickedException(String reason) {
            super(reason, null, false, false);
        }
    }

    /** 固定回報的區塊接收速度，讓每次測試的區塊傳送節奏一致。 */
    private static final float CHUNKS_PER_TICK = 20;
    private static final int MAX_KNOWN_PACKS = 64;
    private static final int MAX_PENDING = 1 << 20;

    final int index;
    final String name;
    private final int viewDistance;
    private final PacketWriter writer;
    final FrameDecoder decoder;

    Phase phase = Phase.WAITING;
    SocketChannel channel;
    SelectionKey key;
    long connectAt;
    long lastReadAt;
    long closeDeadline;
    long leftAt;
    /** 已經進入遊戲並回覆過第一次位置同步。 */
    boolean joined;
    long nextTickAt;

    private int threshold = -1;
    private ByteBuffer pending;
    private boolean announceLoaded = true;

    private Movement movement = Movement.STAND;
    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private float anchorYaw;
    private float anchorPitch;
    private long step;
    private boolean positioned;
    private double x;
    private double z;
    private float yaw;

    long moves;
    long bytesIn;
    long bytesOut;
    long baseMoves;
    long basePackets;
    long baseBytesIn;
    long baseBytesOut;

    Bot(int index, int viewDistance, PacketWriter writer, Inflater inflater) {
        this.index = index;
        this.name = name(index);
        this.viewDistance = viewDistance;
        this.writer = writer;
        this.decoder = new FrameDecoder(inflater, this);
    }

    static String name(int index) {
        return String.format("b%04d", index);
    }

    boolean ticking() {
        return positioned && phase == Phase.PLAY;
    }

    void startLogin(int port) throws IOException, ProtocolException {
        phase = Phase.LOGIN;
        writer.begin(Packets.HANDSHAKE_OUT_INTENTION).varInt(Packets.PROTOCOL).string(Options.HOST).int16(port)
            .varInt(Packets.INTENT_LOGIN).end(threshold);
        writer.begin(Packets.LOGIN_OUT_HELLO).string(name)
            .uuid(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8))).end(threshold);
        flush();
    }

    void move(Movement movement) {
        this.movement = movement;
        step = 0;
    }

    void tick() throws IOException, ProtocolException {
        // 伺服器沒有在讀取時不再堆積位置封包，少送的次數會反映在 moves
        if (pending != null) {
            return;
        }
        x = anchorX + movement.dx(step);
        z = anchorZ + movement.dz(step);
        yaw = movement.yaw(step, anchorYaw);
        writer.begin(Packets.PLAY_OUT_MOVE_POS_ROT).float64(x).float64(anchorY).float64(z)
            .float32(yaw).float32(anchorPitch).int8(1).end(threshold);
        writer.begin(Packets.PLAY_OUT_CLIENT_TICK_END).end(threshold);
        step++;
        moves++;
        flush();
    }

    /** 送出已完成的封包；寫不完的留到可以寫入時。 */
    void flush() throws IOException, ProtocolException {
        ByteBuffer data = writer.take();
        if (!data.hasRemaining()) {
            return;
        }
        if (pending == null) {
            bytesOut += channel.write(data);
            if (!data.hasRemaining()) {
                return;
            }
        }
        int kept = pending == null ? 0 : pending.remaining();
        if (kept + data.remaining() > MAX_PENDING) {
            throw new ProtocolException("伺服器沒有讀取資料，待送內容過多");
        }
        ByteBuffer merged = ByteBuffer.allocate(kept + data.remaining());
        if (pending != null) {
            merged.put(pending);
        }
        pending = merged.put(data).flip();
        key.interestOpsOr(SelectionKey.OP_WRITE);
    }

    void writable() throws IOException {
        if (pending != null) {
            bytesOut += channel.write(pending);
            if (pending.hasRemaining()) {
                return;
            }
            pending = null;
        }
        key.interestOpsAnd(~SelectionKey.OP_WRITE);
    }

    @Override
    public boolean wants(int id) throws ProtocolException {
        int count = switch (phase) {
            case LOGIN -> Packets.LOGIN_IN_COUNT;
            case CONFIG -> Packets.CONFIG_IN_COUNT;
            default -> Packets.PLAY_IN_COUNT;
        };
        if (id < 0 || id >= count) {
            throw new ProtocolException("不存在的封包編號 " + id + "（" + phase + "）");
        }
        return switch (phase) {
            case LOGIN -> true;
            case CONFIG -> switch (id) {
                case Packets.CONFIG_IN_COOKIE_REQUEST, Packets.CONFIG_IN_DISCONNECT, Packets.CONFIG_IN_FINISH,
                    Packets.CONFIG_IN_KEEP_ALIVE, Packets.CONFIG_IN_PING, Packets.CONFIG_IN_RESOURCE_PACK_PUSH,
                    Packets.CONFIG_IN_TRANSFER, Packets.CONFIG_IN_SELECT_KNOWN_PACKS,
                    Packets.CONFIG_IN_CODE_OF_CONDUCT -> true;
                default -> false;
            };
            default -> switch (id) {
                case Packets.PLAY_IN_CHUNK_BATCH_FINISHED, Packets.PLAY_IN_COOKIE_REQUEST, Packets.PLAY_IN_DISCONNECT,
                    Packets.PLAY_IN_KEEP_ALIVE, Packets.PLAY_IN_PING, Packets.PLAY_IN_PLAYER_POSITION,
                    Packets.PLAY_IN_RESOURCE_PACK_PUSH, Packets.PLAY_IN_RESPAWN, Packets.PLAY_IN_SET_HEALTH,
                    Packets.PLAY_IN_START_CONFIGURATION, Packets.PLAY_IN_TRANSFER -> true;
                default -> false;
            };
        };
    }

    @Override
    public void packet(int id, PacketReader in) throws ProtocolException {
        switch (phase) {
            case LOGIN -> login(id, in);
            case CONFIG -> config(id, in);
            default -> play(id, in);
        }
    }

    private void login(int id, PacketReader in) throws ProtocolException {
        switch (id) {
            case Packets.LOGIN_IN_DISCONNECT -> throw new KickedException(ChatText.fromJson(in.string()));
            case Packets.LOGIN_IN_ENCRYPTION -> throw new ProtocolException("伺服器要求加密，只支援離線模式");
            case Packets.LOGIN_IN_FINISHED -> {
                writer.begin(Packets.LOGIN_OUT_ACKNOWLEDGED).end(threshold);
                phase = Phase.CONFIG;
                writer.begin(Packets.CONFIG_OUT_CLIENT_INFORMATION).string("en_us").int8(viewDistance)
                    .varInt(0)      // 聊天：完整顯示
                    .bool(true)     // 聊天顏色
                    .int8(0x7f)     // 外觀部位全開
                    .varInt(1)      // 慣用手：右手
                    .bool(false)    // 文字過濾
                    .bool(true)     // 允許列在伺服器清單
                    .varInt(0)      // 粒子：全部
                    .end(threshold);
            }
            case Packets.LOGIN_IN_COMPRESSION -> {
                threshold = in.varInt();
                in.end();
                if (threshold >= 0) {
                    decoder.enableCompression();
                }
            }
            case Packets.LOGIN_IN_CUSTOM_QUERY ->
                writer.begin(Packets.LOGIN_OUT_CUSTOM_QUERY_ANSWER).varInt(in.varInt()).bool(false).end(threshold);
            case Packets.LOGIN_IN_COOKIE_REQUEST -> noCookie(Packets.LOGIN_OUT_COOKIE_RESPONSE, in);
            default -> throw new IllegalStateException();
        }
    }

    private void config(int id, PacketReader in) throws ProtocolException {
        switch (id) {
            case Packets.CONFIG_IN_COOKIE_REQUEST -> noCookie(Packets.CONFIG_OUT_COOKIE_RESPONSE, in);
            case Packets.CONFIG_IN_DISCONNECT -> throw new KickedException(ChatText.fromNbt(in));
            case Packets.CONFIG_IN_FINISH -> {
                in.end();
                writer.begin(Packets.CONFIG_OUT_FINISH).end(threshold);
                phase = Phase.PLAY;
                announceLoaded = true;
            }
            case Packets.CONFIG_IN_KEEP_ALIVE -> keepAlive(Packets.CONFIG_OUT_KEEP_ALIVE, in);
            case Packets.CONFIG_IN_PING -> pong(Packets.CONFIG_OUT_PONG, in);
            case Packets.CONFIG_IN_RESOURCE_PACK_PUSH -> resourcePack(Packets.CONFIG_OUT_RESOURCE_PACK, in);
            case Packets.CONFIG_IN_TRANSFER -> throw new ProtocolException("不接受轉移到其他伺服器");
            case Packets.CONFIG_IN_SELECT_KNOWN_PACKS -> knownPacks(in);
            case Packets.CONFIG_IN_CODE_OF_CONDUCT ->
                writer.begin(Packets.CONFIG_OUT_ACCEPT_CODE_OF_CONDUCT).end(threshold);
            default -> throw new IllegalStateException();
        }
    }

    private void play(int id, PacketReader in) throws ProtocolException {
        switch (id) {
            case Packets.PLAY_IN_CHUNK_BATCH_FINISHED -> {
                in.varInt();
                in.end();
                writer.begin(Packets.PLAY_OUT_CHUNK_BATCH_RECEIVED).float32(CHUNKS_PER_TICK).end(threshold);
            }
            case Packets.PLAY_IN_COOKIE_REQUEST -> noCookie(Packets.PLAY_OUT_COOKIE_RESPONSE, in);
            case Packets.PLAY_IN_DISCONNECT -> throw new KickedException(ChatText.fromNbt(in));
            case Packets.PLAY_IN_KEEP_ALIVE -> keepAlive(Packets.PLAY_OUT_KEEP_ALIVE, in);
            case Packets.PLAY_IN_PING -> pong(Packets.PLAY_OUT_PONG, in);
            case Packets.PLAY_IN_PLAYER_POSITION -> position(in);
            case Packets.PLAY_IN_RESOURCE_PACK_PUSH -> resourcePack(Packets.PLAY_OUT_RESOURCE_PACK, in);
            case Packets.PLAY_IN_RESPAWN -> announceLoaded = true;
            case Packets.PLAY_IN_SET_HEALTH -> {
                if (in.float32() <= 0) {
                    writer.begin(Packets.PLAY_OUT_CLIENT_COMMAND).varInt(0).end(threshold);
                }
            }
            case Packets.PLAY_IN_START_CONFIGURATION -> {
                in.end();
                writer.begin(Packets.PLAY_OUT_CONFIGURATION_ACKNOWLEDGED).end(threshold);
                phase = Phase.CONFIG;
                positioned = false;
            }
            case Packets.PLAY_IN_TRANSFER -> throw new ProtocolException("不接受轉移到其他伺服器");
            default -> throw new IllegalStateException();
        }
    }

    private void position(PacketReader in) throws ProtocolException {
        int id = in.varInt();
        double newX = in.float64();
        double newY = in.float64();
        double newZ = in.float64();
        in.bytes(3 * Double.BYTES);   // 速度，不模擬物理所以用不到
        float newYaw = in.float32();
        float newPitch = in.float32();
        int relative = in.int32();
        in.end();
        anchorX = x = (relative & 1) != 0 ? x + newX : newX;
        anchorY = (relative & 2) != 0 ? anchorY + newY : newY;
        anchorZ = z = (relative & 4) != 0 ? z + newZ : newZ;
        anchorYaw = yaw = (relative & 8) != 0 ? yaw + newYaw : newYaw;
        anchorPitch = Math.clamp((relative & 16) != 0 ? anchorPitch + newPitch : newPitch, -90f, 90f);
        if (!Double.isFinite(anchorX + anchorY + anchorZ) || !Float.isFinite(anchorYaw + newPitch)) {
            throw new ProtocolException("位置同步的數值無效");
        }
        step = 0;
        writer.begin(Packets.PLAY_OUT_ACCEPT_TELEPORTATION).varInt(id).float64(anchorX).float64(anchorY)
            .float64(anchorZ).float32(anchorYaw).float32(anchorPitch).end(threshold);
        if (announceLoaded) {
            announceLoaded = false;
            writer.begin(Packets.PLAY_OUT_PLAYER_LOADED).end(threshold);
        }
        positioned = true;
        joined = true;
    }

    private void keepAlive(int replyId, PacketReader in) throws ProtocolException {
        long id = in.int64();
        in.end();
        writer.begin(replyId).int64(id).end(threshold);
    }

    private void pong(int replyId, PacketReader in) throws ProtocolException {
        int id = in.int32();
        in.end();
        writer.begin(replyId).int32(id).end(threshold);
    }

    private void noCookie(int replyId, PacketReader in) throws ProtocolException {
        String cookie = in.string();
        in.end();
        writer.begin(replyId).string(cookie).bool(false).end(threshold);
    }

    /** 不下載，直接回報成功，避免伺服器一直等待。 */
    private void resourcePack(int replyId, PacketReader in) throws ProtocolException {
        byte[] id = in.bytes(16);
        writer.begin(replyId).bytes(id).varInt(Packets.RESOURCE_PACK_ACCEPTED).end(threshold);
        writer.begin(replyId).bytes(id).varInt(Packets.RESOURCE_PACK_LOADED).end(threshold);
    }

    /** 回報擁有伺服器列出的所有資料包，伺服器就不用傳送完整的 registry 內容。 */
    private void knownPacks(PacketReader in) throws ProtocolException {
        int count = in.varInt();
        byte[] packs = in.rest();
        if (count < 0 || count > MAX_KNOWN_PACKS) {
            count = 0;
            packs = new byte[0];
        }
        writer.begin(Packets.CONFIG_OUT_SELECT_KNOWN_PACKS).varInt(count).bytes(packs).end(threshold);
    }
}
