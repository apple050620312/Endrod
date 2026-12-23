package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.Inflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FrameDecoderTest {
    private static final int WANTED = 0x90;
    private static final int IGNORED = 0x91;

    private final List<byte[]> received = new ArrayList<>();
    private final FrameDecoder decoder = new FrameDecoder(new Inflater(), new FrameDecoder.Handler() {
        @Override
        public boolean wants(int id) throws ProtocolException {
            if (id != WANTED && id != IGNORED) {
                throw new ProtocolException("id " + id);
            }
            return id == WANTED;
        }

        @Override
        public void packet(int id, PacketReader data) throws ProtocolException {
            received.add(data.rest());
        }
    });

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        new Random(length).nextBytes(bytes);
        // 一半內容重複，讓壓縮真的會用到動態 Huffman 表
        for (int i = 0; i < length; i += 2) {
            bytes[i] = (byte) (i / 64);
        }
        return bytes;
    }

    /** 任何切法都要得到相同結果，包含一次收到多個封包。 */
    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 64, 256})
    void splitsAndMerges(int threshold) throws Exception {
        PacketWriter writer = new PacketWriter();
        int[] sizes = {0, 1, 3, 4, 100, 500, 600, 20_000, 0, 7, 300_000, 5};
        for (int size : sizes) {
            writer.begin(IGNORED).bytes(random(size)).end(threshold);
            writer.begin(WANTED).bytes(random(size)).end(threshold);
        }
        ByteBuffer stream = writer.take();
        if (threshold >= 0) {
            decoder.enableCompression();
        }
        for (int chunk : new int[] {1, 2, 3, 7, 64, 511, 65_536, stream.limit()}) {
            received.clear();
            long before = decoder.packets;
            for (int at = 0; at < stream.limit(); at += chunk) {
                decoder.feed(stream.slice(at, Math.min(chunk, stream.limit() - at)));
            }
            assertEquals(sizes.length, received.size(), "chunk " + chunk);
            for (int i = 0; i < sizes.length; i++) {
                assertArrayEquals(random(sizes[i]), received.get(i), "chunk " + chunk + " packet " + i);
            }
            assertEquals(2 * sizes.length, decoder.packets - before);
        }
    }

    private void rejects(int... bytes) {
        byte[] data = new byte[bytes.length];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) bytes[i];
        }
        assertThrows(ProtocolException.class, () -> decoder.feed(ByteBuffer.wrap(data)));
    }

    @Test
    void rejectsEmptyFrame() {
        rejects(0);
    }

    @Test
    void rejectsLongLength() {
        rejects(0xff, 0xff, 0xff, 1);
    }

    @Test
    void rejectsTruncatedId() {
        rejects(1, 0x80);
    }

    @Test
    void rejectsUnknownId() {
        rejects(1, 5);
    }

    @Test
    void rejectsCorruptCompression() {
        decoder.enableCompression();
        rejects(6, 100, 1, 2, 3, 4, 5);
    }

    @Test
    void rejectsWrongInflatedLength() {
        PacketWriter writer = new PacketWriter();
        writer.begin(WANTED).bytes(new byte[90]).end(0);
        ByteBuffer data = writer.take();
        // 第二個 VarInt 是壓縮前長度（92），改小之後就和實際內容不符
        data.put(1, (byte) 50);
        decoder.enableCompression();
        assertThrows(ProtocolException.class, () -> decoder.feed(data));
    }
}
