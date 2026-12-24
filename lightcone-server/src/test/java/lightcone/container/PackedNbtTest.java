package lightcone.container;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PackedNbtTest {

    private static final String[] WORDS = {"Slot", "id", "count", "components", "minecraft:stone", "minecraft:container", "minecraft:", "minecraft:no_such_item", "other:stone", "", "a", "é", "物品", "\uD800", "\uDC00x", "😀", "\0", "minecraft:物"};

    @BeforeAll
    static void setup() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static String string(final Random random) {
        if (random.nextInt(3) > 0) {
            return WORDS[random.nextInt(WORDS.length)];
        }
        final char[] chars = new char[random.nextInt(random.nextInt(20) == 0 ? 3000 : 12)];
        final int limit = random.nextBoolean() ? 0x7F : random.nextBoolean() ? 0x100 : 0x10000;
        for (int i = 0; i < chars.length; i++) {
            chars[i] = (char) random.nextInt(limit);
        }
        return new String(chars);
    }

    private static Tag any(final Random random, final int depth) {
        return switch (random.nextInt(depth <= 0 ? 10 : 14)) {
            case 0 -> ByteTag.valueOf((byte) random.nextInt());
            case 1 -> ShortTag.valueOf((short) random.nextInt());
            case 2 -> IntTag.valueOf(random.nextInt() >> random.nextInt(32));
            case 3 -> LongTag.valueOf(random.nextLong() >> random.nextInt(64));
            case 4 -> FloatTag.valueOf(Float.intBitsToFloat(random.nextInt()));
            case 5 -> DoubleTag.valueOf(Double.longBitsToDouble(random.nextLong()));
            case 6 -> StringTag.valueOf(string(random));
            case 7 -> {
                final byte[] values = new byte[random.nextInt(9)];
                random.nextBytes(values);
                yield new ByteArrayTag(values);
            }
            case 8 -> new IntArrayTag(random.ints(random.nextInt(9)).toArray());
            case 9 -> new LongArrayTag(random.longs(random.nextInt(9)).toArray());
            case 10, 11 -> list(random, depth);
            default -> {
                final CompoundTag tag = new CompoundTag();
                for (int i = random.nextInt(8); i > 0; i--) {
                    tag.put(string(random), any(random, depth - 1));
                }
                yield tag;
            }
        };
    }

    /** 一半是同一種型別，一半混合。 */
    private static ListTag list(final Random random, final int depth) {
        final ListTag list = new ListTag();
        final boolean mixed = random.nextBoolean();
        for (int i = random.nextInt(8); i > 0; i--) {
            list.add(mixed ? any(random, depth - 1) : IntTag.valueOf(random.nextInt()));
        }
        return list;
    }

    /** 相等之外也比較寫進檔案的位元組，才抓得到 NaN 這類「相等但不同」的內容。鍵的順序可能不同，所以排序後再寫。 */
    private static byte[] written(final Tag tag) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream output = new DataOutputStream(bytes);
        write(tag, output);
        return bytes.toByteArray();
    }

    private static void write(final Tag tag, final DataOutputStream output) throws IOException {
        output.writeByte(tag.getId());
        if (tag instanceof final CompoundTag compound) {
            for (final String key : new java.util.TreeSet<>(compound.keySet())) {
                output.writeChars(key);
                write(compound.get(key), output);
            }
        } else if (tag instanceof final ListTag list) {
            output.writeInt(list.size());
            for (final Tag element : list) {
                write(element, output);
            }
        } else if (tag instanceof final StringTag string) {
            output.writeInt(string.value().length());
            output.writeChars(string.value());
        } else {
            NbtIo.writeUnnamedTag(tag, output);
        }
    }

    @Test
    void anyTagSurvivesUnchanged() throws IOException {
        for (int seed = 0; seed < 200_000; seed++) {
            final Random random = new Random(seed);
            final ListTag tag = list(random, 5);
            final ListTag restored = PackedNbt.unpack(PackedNbt.pack(tag));
            assertEquals(tag, restored, "seed " + seed);
            assertArrayEquals(written(tag), written(restored), "seed " + seed);
        }
    }

    @Test
    void edgesSurviveUnchanged() throws IOException {
        final ListTag tag = new ListTag();
        for (final int value : new int[]{0, 1, -1, 63, 64, -64, -65, 8191, 8192, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            tag.add(IntTag.valueOf(value));
        }
        for (final long value : new long[]{0, -1, Long.MAX_VALUE, Long.MIN_VALUE}) {
            tag.add(LongTag.valueOf(value));
        }
        tag.add(FloatTag.valueOf(-0.0F));
        tag.add(DoubleTag.valueOf(-0.0));
        tag.add(StringTag.valueOf("x".repeat(65535)));
        tag.add(StringTag.valueOf("字".repeat(40000)));
        tag.add(new ByteArrayTag(new byte[300_000]));
        assertArrayEquals(written(tag), written(PackedNbt.unpack(PackedNbt.pack(tag))));
        assertEquals(new ListTag(), PackedNbt.unpack(PackedNbt.pack(new ListTag())));
    }

    @Test
    void tooDeepOrTooLargeIsRefused() {
        ListTag deep = new ListTag();
        for (int i = 0; i < 200; i++) {
            final ListTag outer = new ListTag();
            outer.add(deep);
            deep = outer;
        }
        final ListTag refused = deep;
        assertThrows(UnsupportedOperationException.class, () -> PackedNbt.pack(refused));
        final ListTag large = new ListTag();
        large.add(new ByteArrayTag(new byte[17 << 20]));
        assertThrows(UnsupportedOperationException.class, () -> PackedNbt.pack(large));
        // 拒絕之後，同一條執行緒的下一次壓縮不受影響
        final ListTag next = list(new Random(3), 4);
        assertEquals(next, PackedNbt.unpack(PackedNbt.pack(next)));
    }

    /** 壞掉的位元組只能丟出一般例外，不可以配置大量記憶體或停不下來。 */
    @Test
    void damagedBytesFailCleanly() {
        int failed = 0;
        for (int seed = 0; seed < 100_000; seed++) {
            final Random random = new Random(seed);
            byte[] bytes = PackedNbt.pack(list(random, 4));
            if (random.nextBoolean()) {
                bytes = java.util.Arrays.copyOf(bytes, random.nextInt(bytes.length + 1));
            }
            for (int i = random.nextInt(4); i > 0 && bytes.length > 0; i--) {
                bytes[random.nextInt(bytes.length)] = (byte) random.nextInt();
            }
            try {
                PackedNbt.unpack(bytes);
            } catch (final RuntimeException ex) {
                failed++;
            }
        }
        assertTrue(failed > 10_000, "只有 " + failed + " 次失敗");
    }
}
