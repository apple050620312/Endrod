package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.zip.Deflater;

/** 組出要送的封包並加上長度與壓縮標頭。每條事件迴圈共用一個，內容送出後就清空。 */
final class PacketWriter {
    private final Deflater deflater = new Deflater();
    private byte[] body = new byte[512];
    private int bodyLength;
    private byte[] out = new byte[4096];
    private int outLength;

    PacketWriter begin(int id) {
        bodyLength = 0;
        return varInt(id);
    }

    PacketWriter varInt(int value) {
        reserve(5);
        bodyLength = putVarInt(body, bodyLength, value);
        return this;
    }

    PacketWriter int8(int value) {
        reserve(1);
        body[bodyLength++] = (byte) value;
        return this;
    }

    PacketWriter bool(boolean value) {
        return int8(value ? 1 : 0);
    }

    PacketWriter int16(int value) {
        return int8(value >> 8).int8(value);
    }

    PacketWriter int32(int value) {
        return int16(value >> 16).int16(value);
    }

    PacketWriter int64(long value) {
        return int32((int) (value >> 32)).int32((int) value);
    }

    PacketWriter float32(float value) {
        return int32(Float.floatToRawIntBits(value));
    }

    PacketWriter float64(double value) {
        return int64(Double.doubleToRawLongBits(value));
    }

    PacketWriter bytes(byte[] value) {
        reserve(value.length);
        System.arraycopy(value, 0, body, bodyLength, value.length);
        bodyLength += value.length;
        return this;
    }

    PacketWriter string(String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        return varInt(utf8.length).bytes(utf8);
    }

    PacketWriter uuid(UUID value) {
        return int64(value.getMostSignificantBits()).int64(value.getLeastSignificantBits());
    }

    /** 完成目前的封包。{@code threshold} 小於 0 代表這條連線沒有啟用壓縮。 */
    void end(int threshold) {
        byte[] content = body;
        int length = bodyLength;
        int inflated = -1;
        if (threshold >= 0) {
            inflated = 0;
            if (length >= threshold) {
                inflated = length;
                deflater.setInput(body, 0, length);
                deflater.finish();
                content = new byte[length + length / 1000 + 64];
                length = deflater.deflate(content);
                deflater.reset();
            }
        }
        int needed = outLength + length + 10;
        if (needed > out.length) {
            out = Arrays.copyOf(out, Math.max(needed, out.length * 2));
        }
        if (inflated < 0) {
            outLength = putVarInt(out, outLength, length);
        } else {
            outLength = putVarInt(out, outLength, varIntSize(inflated) + length);
            outLength = putVarInt(out, outLength, inflated);
        }
        System.arraycopy(content, 0, out, outLength, length);
        outLength += length;
    }

    /** 取出所有已完成的封包並清空。回傳的緩衝區在下一次寫入前有效。 */
    ByteBuffer take() {
        ByteBuffer result = ByteBuffer.wrap(out, 0, outLength);
        outLength = 0;
        return result;
    }

    void close() {
        deflater.end();
    }

    private static int putVarInt(byte[] target, int at, int value) {
        while ((value & ~0x7f) != 0) {
            target[at++] = (byte) (value | 0x80);
            value >>>= 7;
        }
        target[at++] = (byte) value;
        return at;
    }

    private static int varIntSize(int value) {
        return value == 0 ? 1 : (38 - Integer.numberOfLeadingZeros(value)) / 7;
    }

    private void reserve(int extra) {
        if (bodyLength + extra > body.length) {
            body = Arrays.copyOf(body, Math.max(bodyLength + extra, body.length * 2));
        }
    }
}
