package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** 讀取一個封包的內容（不含編號）。超出範圍一律視為協定錯誤。 */
final class PacketReader {
    private final ByteBuffer data;

    PacketReader(byte[] data, int offset, int length) {
        this.data = ByteBuffer.wrap(data, offset, length);
    }

    int remaining() {
        return data.remaining();
    }

    int varInt() throws ProtocolException {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            byte b = need(1).get();
            value |= (b & 0x7f) << (7 * i);
            if (b >= 0) {
                return value;
            }
        }
        throw new ProtocolException("VarInt 太長");
    }

    int int32() throws ProtocolException {
        return need(4).getInt();
    }

    long int64() throws ProtocolException {
        return need(8).getLong();
    }

    float float32() throws ProtocolException {
        return need(4).getFloat();
    }

    double float64() throws ProtocolException {
        return need(8).getDouble();
    }

    byte[] bytes(int length) throws ProtocolException {
        need(length);
        byte[] result = new byte[length];
        data.get(result);
        return result;
    }

    byte[] rest() throws ProtocolException {
        return bytes(data.remaining());
    }

    String string() throws ProtocolException {
        return new String(bytes(varInt()), StandardCharsets.UTF_8);
    }

    InputStream stream() {
        return new ByteArrayInputStream(data.array(), data.arrayOffset() + data.position(), data.remaining());
    }

    void end() throws ProtocolException {
        if (data.hasRemaining()) {
            throw new ProtocolException("封包多出 " + data.remaining() + " 位元組");
        }
    }

    private ByteBuffer need(int length) throws ProtocolException {
        if (length < 0 || data.remaining() < length) {
            throw new ProtocolException("封包內容不完整");
        }
        return data;
    }
}
