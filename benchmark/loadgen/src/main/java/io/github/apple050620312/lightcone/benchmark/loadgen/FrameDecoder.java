package io.github.apple050620312.lightcone.benchmark.loadgen;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** 把位元組流切成封包。先看封包編號，用不到的內容直接略過，不暫存也不解壓縮。 */
final class FrameDecoder {
    interface Handler {
        /** 編號不屬於目前階段時應該丟出例外。 */
        boolean wants(int id) throws ProtocolException;

        void packet(int id, PacketReader data) throws ProtocolException;
    }

    private static final int LENGTH_BYTES = 3;
    private static final int ID_BYTES = 5;
    /** 壓縮資料要先解出編號，動態 Huffman 表會排在第一個位元組之前，所以多看一些。 */
    private static final int COMPRESSED_PEEK = 512;
    /** 會解析的封包都很小，超過這個大小就是錯誤資料。 */
    private static final int MAX_WANTED = 1 << 21;
    private static final int KEEP_BUFFER = 4096;

    private final Inflater inflater;
    private final Handler handler;
    private boolean compressed;
    private byte[] buffer = new byte[64];
    private int have;
    private int want;
    private int frameLength;
    private int lengthBytes;
    private int skip;
    private boolean inFrame;
    long packets;

    FrameDecoder(Inflater inflater, Handler handler) {
        this.inflater = inflater;
        this.handler = handler;
    }

    /** 從下一個封包開始使用壓縮格式。可以在處理封包時呼叫。 */
    void enableCompression() {
        compressed = true;
    }

    void feed(ByteBuffer in) throws ProtocolException {
        while (in.hasRemaining()) {
            if (skip > 0) {
                int n = Math.min(skip, in.remaining());
                in.position(in.position() + n);
                skip -= n;
            } else if (!inFrame) {
                readLength(in.get());
            } else {
                int n = Math.min(want - have, in.remaining());
                in.get(buffer, have, n);
                have += n;
                if (have == want) {
                    examine();
                }
            }
        }
    }

    private void readLength(byte b) throws ProtocolException {
        frameLength |= (b & 0x7f) << (7 * lengthBytes++);
        if (b < 0) {
            if (lengthBytes == LENGTH_BYTES) {
                throw new ProtocolException("封包長度超過 3 個位元組");
            }
            return;
        }
        if (frameLength == 0) {
            throw new ProtocolException("封包長度為 0");
        }
        inFrame = true;
        have = 0;
        need(Math.min(frameLength, compressed ? COMPRESSED_PEEK : ID_BYTES));
    }

    private void need(int length) {
        want = length;
        if (buffer.length < length) {
            buffer = Arrays.copyOf(buffer, length);
        }
    }

    private void examine() throws ProtocolException {
        PacketReader head = new PacketReader(buffer, 0, have);
        int inflatedLength = compressed ? head.varInt() : 0;
        int headerLength = have - head.remaining();
        byte[] content = buffer;
        int offset = headerLength;
        int length = have - headerLength;
        if (inflatedLength != 0) {
            if (inflatedLength < 0) {
                throw new ProtocolException("壓縮前長度是負數");
            }
            content = new byte[Math.min(inflatedLength, ID_BYTES)];
            offset = 0;
            length = inflate(headerLength, content, false);
            if (length < content.length && have < frameLength) {
                need(frameLength);
                return;
            }
        }
        PacketReader reader = new PacketReader(content, offset, length);
        int id = reader.varInt();
        if (!handler.wants(id)) {
            finish();
            return;
        }
        if (inflatedLength > MAX_WANTED) {
            throw new ProtocolException("封包太大");
        }
        if (have < frameLength) {
            need(frameLength);
            return;
        }
        if (inflatedLength != 0) {
            content = new byte[inflatedLength];
            inflate(headerLength, content, true);
            reader = new PacketReader(content, 0, content.length);
            reader.varInt();
        }
        finish();
        handler.packet(id, reader);
    }

    private int inflate(int from, byte[] target, boolean complete) throws ProtocolException {
        try {
            inflater.setInput(buffer, from, have - from);
            int total = 0;
            int n;
            while (total < target.length && (n = inflater.inflate(target, total, target.length - total)) > 0) {
                total += n;
            }
            if (complete && (total != target.length || inflater.inflate(new byte[1]) != 0 || !inflater.finished())) {
                throw new ProtocolException("解壓縮後的長度不符");
            }
            return total;
        } catch (DataFormatException e) {
            throw new ProtocolException("壓縮資料損毀");
        } finally {
            inflater.reset();
        }
    }

    private void finish() {
        packets++;
        skip = frameLength - have;
        inFrame = false;
        frameLength = 0;
        lengthBytes = 0;
    }

    /** 大封包處理完就放掉暫存空間，避免每個 bot 長期占用記憶體。 */
    void trim() {
        if (!inFrame && buffer.length > KEEP_BUFFER) {
            buffer = new byte[64];
        }
    }
}
