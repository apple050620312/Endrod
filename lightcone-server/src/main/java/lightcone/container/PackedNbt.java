package lightcone.container;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

/**
 * NBT 的緊湊位元組格式，只留在記憶體裡，不會寫進檔案，所以格式可以隨版本改變。
 *
 * <p>物品的 NBT 大半是重複的鍵名與登錄檔 ID，這些字串換成字串表的編號，整數改用變動長度。
 * 型別、字串（包含不成對的代理字元）與浮點數的位元都原樣保留，還原後和原本的 NBT 相等。
 */
final class PackedNbt {

    /** 超過就不壓縮，避免還原時堆疊溢位。一般物品連同巢狀界伏盒不到 30 層。 */
    private static final int MAX_DEPTH = 100;
    private static final int MAX_BYTES = 16 << 20;
    private static final int KEPT_BUFFER = 256 << 10;
    private static final byte MIXED = -1;

    private static final int LATIN1 = 0;
    private static final int VANILLA_ID = 1;
    private static final int UTF16 = 2;
    private static final String VANILLA_PREFIX = Identifier.DEFAULT_NAMESPACE + ":";

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static final ThreadLocal<Writer> WRITER = ThreadLocal.withInitial(Writer::new);

    private PackedNbt() {}

    /** 不能壓縮（太深、太大）時丟出 {@link UnsupportedOperationException}。 */
    static byte[] pack(final ListTag tag) {
        final Writer writer = WRITER.get();
        try {
            writer.position = 0;
            writer.list(tag, 0);
            return Arrays.copyOf(writer.buffer, writer.position);
        } finally {
            if (writer.buffer.length > KEPT_BUFFER) {
                writer.buffer = new byte[1024];
            }
        }
    }

    /** 每次都建立新的 NBT。位元組不完整或多出內容時丟出 {@link RuntimeException}。 */
    static ListTag unpack(final byte[] bytes) {
        final Reader reader = new Reader(bytes);
        final ListTag tag = reader.list();
        if (reader.position != bytes.length) {
            throw new IllegalStateException("Read " + reader.position + " of " + bytes.length + " bytes");
        }
        return tag;
    }

    /** 編號只在這次執行中有效。前 64 個只占一個位元組，所以把最常見的鍵名放在前面。 */
    private static final class Words {

        private static final String[] COMMON = {
            "Slot", "id", "count", "components", "slot", "item", "text", "color", "extra", "italic", "bold", "minecraft:container",
            "minecraft:custom_name", "minecraft:lore", "minecraft:enchantments", "minecraft:stored_enchantments", "minecraft:damage",
            "minecraft:custom_data", "minecraft:potion_contents", "minecraft:written_book_content", "minecraft:repair_cost",
            "minecraft:custom_model_data", "minecraft:block_entity_data", "minecraft:profile", "minecraft:tooltip_display",
            "PublicBukkitValues", "underlined", "strikethrough", "obfuscated", "translate", "with", "type", "amount", "operation",
            "raw", "pages", "title", "author", "resolved", "potion", "name", "value", "signature", "properties", "levels", "hidden_components",
        };
        private static final String[] BY_INDEX;
        private static final Object2IntOpenHashMap<String> TO_INDEX = new Object2IntOpenHashMap<>();

        static {
            TO_INDEX.defaultReturnValue(-1);
            final List<String> words = new ArrayList<>(List.of(COMMON));
            BuiltInRegistries.DATA_COMPONENT_TYPE.keySet().forEach(id -> words.add(id.toString()));
            BuiltInRegistries.ITEM.keySet().forEach(id -> words.add(id.toString()));
            final List<String> unique = new ArrayList<>(words.size());
            for (final String word : words) {
                if (TO_INDEX.putIfAbsent(word, unique.size()) == -1) {
                    unique.add(word);
                }
            }
            BY_INDEX = unique.toArray(String[]::new);
        }
    }

    private static final class Writer {

        private byte[] buffer = new byte[1024];
        private int position;

        private int reserve(final int bytes) {
            final int start = this.position;
            if (bytes > MAX_BYTES - start) {
                throw new UnsupportedOperationException("NBT is too large to pack");
            }
            if (start + bytes > this.buffer.length) {
                this.buffer = Arrays.copyOf(this.buffer, Math.max(this.buffer.length * 2, start + bytes));
            }
            this.position = start + bytes;
            return start;
        }

        private void raw(final int value) {
            final int at = this.reserve(1);
            this.buffer[at] = (byte) value;
        }

        private void unsigned(int value) {
            while ((value & ~0x7F) != 0) {
                this.raw(value | 0x80);
                value >>>= 7;
            }
            this.raw(value);
        }

        private void string(final String value) {
            final int word = Words.TO_INDEX.getInt(value);
            if (word >= 0) {
                this.unsigned(word << 1);
                return;
            }
            final int length = value.length();
            if (length > MAX_BYTES) {
                throw new UnsupportedOperationException("NBT is too large to pack");
            }
            for (int i = 0; i < length; i++) {
                if (value.charAt(i) > 0xFF) {
                    this.unsigned(length << 3 | UTF16 << 1 | 1);
                    final int at = this.reserve(length * 2);
                    for (int k = 0; k < length; k++) {
                        SHORT.set(this.buffer, at + k * 2, (short) value.charAt(k));
                    }
                    return;
                }
            }
            final int skipped = value.startsWith(VANILLA_PREFIX) ? VANILLA_PREFIX.length() : 0;
            this.unsigned(length - skipped << 3 | (skipped == 0 ? LATIN1 : VANILLA_ID) << 1 | 1);
            this.bytes(value.getBytes(StandardCharsets.ISO_8859_1), skipped);
        }

        private void bytes(final byte[] value, final int from) {
            final int at = this.reserve(value.length - from);
            System.arraycopy(value, from, this.buffer, at, value.length - from);
        }

        private void list(final ListTag tag, final int depth) {
            if (depth > MAX_DEPTH) {
                throw new UnsupportedOperationException("NBT is too deep to pack");
            }
            final int size = tag.size();
            this.unsigned(size);
            if (size == 0) {
                return;
            }
            byte type = tag.get(0).getId();
            for (int i = 1; i < size; i++) {
                if (tag.get(i).getId() != type) {
                    type = MIXED;
                    break;
                }
            }
            this.raw(type);
            for (int i = 0; i < size; i++) {
                final Tag element = tag.get(i);
                if (type == MIXED) {
                    this.raw(element.getId());
                }
                this.value(element, depth + 1);
            }
        }

        private void compound(final CompoundTag tag, final int depth) {
            if (depth > MAX_DEPTH) {
                throw new UnsupportedOperationException("NBT is too deep to pack");
            }
            this.unsigned(tag.size());
            for (final Map.Entry<String, Tag> entry : tag.entrySet()) {
                this.raw(entry.getValue().getId());
                this.string(entry.getKey());
                this.value(entry.getValue(), depth + 1);
            }
        }

        private void value(final Tag tag, final int depth) {
            switch (tag) {
                case EndTag _ -> this.raw(0);
                case ByteTag number -> this.raw(number.value());
                case ShortTag number -> {
                    final int at = this.reserve(2);
                    SHORT.set(this.buffer, at, number.value());
                }
                case IntTag number -> this.unsigned(number.value() << 1 ^ number.value() >> 31);
                case LongTag number -> this.fixed(number.value());
                case FloatTag number -> {
                    final int at = this.reserve(4);
                    INT.set(this.buffer, at, Float.floatToRawIntBits(number.value()));
                }
                case DoubleTag number -> this.fixed(Double.doubleToRawLongBits(number.value()));
                case StringTag string -> this.string(string.value());
                case ByteArrayTag array -> {
                    this.unsigned(array.getAsByteArray().length);
                    this.bytes(array.getAsByteArray(), 0);
                }
                case IntArrayTag array -> {
                    final int[] values = array.getAsIntArray();
                    this.unsigned(values.length);
                    if (values.length > MAX_BYTES / 4) {
                        throw new UnsupportedOperationException("NBT is too large to pack");
                    }
                    final int at = this.reserve(values.length * 4);
                    for (int i = 0; i < values.length; i++) {
                        INT.set(this.buffer, at + i * 4, values[i]);
                    }
                }
                case LongArrayTag array -> {
                    final long[] values = array.getAsLongArray();
                    this.unsigned(values.length);
                    if (values.length > MAX_BYTES / 8) {
                        throw new UnsupportedOperationException("NBT is too large to pack");
                    }
                    final int at = this.reserve(values.length * 8);
                    for (int i = 0; i < values.length; i++) {
                        LONG.set(this.buffer, at + i * 8, values[i]);
                    }
                }
                case ListTag list -> this.list(list, depth);
                case CompoundTag compound -> this.compound(compound, depth);
            }
        }

        private void fixed(final long value) {
            final int at = this.reserve(8);
            LONG.set(this.buffer, at, value);
        }
    }

    private static final class Reader {

        private final byte[] buffer;
        private int position;

        private Reader(final byte[] buffer) {
            this.buffer = buffer;
        }

        private int unsigned() {
            int value = 0;
            for (int shift = 0; ; shift += 7) {
                final byte next = this.buffer[this.position++];
                value |= (next & 0x7F) << shift;
                if (next >= 0) {
                    return value;
                }
            }
        }

        /** 每個元素至少占一個位元組。先確認剩下的夠用，損壞的長度才不會配置出巨大的陣列。 */
        private int length(final int bytesEach) {
            final int length = this.unsigned();
            if (length < 0 || (long) length * bytesEach > this.buffer.length - this.position) {
                throw new IllegalStateException("Invalid length " + length);
            }
            return length;
        }

        private int skip(final int bytes) {
            final int at = this.position;
            this.position = at + bytes;
            return at;
        }

        private String string() {
            final int head = this.unsigned();
            if ((head & 1) == 0) {
                return Words.BY_INDEX[head >>> 1];
            }
            final int length = head >>> 3;
            switch (head >>> 1 & 3) {
                case LATIN1 -> {
                    return new String(this.buffer, this.skip(length), length, StandardCharsets.ISO_8859_1);
                }
                case VANILLA_ID -> {
                    return VANILLA_PREFIX.concat(new String(this.buffer, this.skip(length), length, StandardCharsets.ISO_8859_1));
                }
                case UTF16 -> {
                    if (length * 2L > this.buffer.length - this.position) {
                        throw new IllegalStateException("Invalid length " + length);
                    }
                    final char[] chars = new char[length];
                    final int at = this.skip(length * 2);
                    for (int i = 0; i < length; i++) {
                        chars[i] = (char) (short) SHORT.get(this.buffer, at + i * 2);
                    }
                    return new String(chars);
                }
                default -> throw new IllegalStateException("Invalid string header " + head);
            }
        }

        private ListTag list() {
            final int size = this.length(1);
            final ArrayList<Tag> values = new ArrayList<>(size);
            if (size > 0) {
                final byte type = this.buffer[this.position++];
                for (int i = 0; i < size; i++) {
                    values.add(this.value(type == MIXED ? this.buffer[this.position++] : type));
                }
            }
            return new ListTag(values);
        }

        private CompoundTag compound() {
            final int size = this.length(2);
            final Object2ObjectOpenHashMap<String, Tag> values = new Object2ObjectOpenHashMap<>(size, 0.8F);
            for (int i = 0; i < size; i++) {
                final byte type = this.buffer[this.position++];
                values.put(this.string(), this.value(type));
            }
            return new CompoundTag(values);
        }

        private Tag value(final byte type) {
            return switch (type) {
                case Tag.TAG_END -> {
                    this.position++;
                    yield EndTag.INSTANCE;
                }
                case Tag.TAG_BYTE -> ByteTag.valueOf(this.buffer[this.position++]);
                case Tag.TAG_SHORT -> ShortTag.valueOf((short) SHORT.get(this.buffer, this.skip(2)));
                case Tag.TAG_INT -> {
                    final int value = this.unsigned();
                    yield IntTag.valueOf(value >>> 1 ^ -(value & 1));
                }
                case Tag.TAG_LONG -> LongTag.valueOf((long) LONG.get(this.buffer, this.skip(8)));
                case Tag.TAG_FLOAT -> FloatTag.valueOf(Float.intBitsToFloat((int) INT.get(this.buffer, this.skip(4))));
                case Tag.TAG_DOUBLE -> DoubleTag.valueOf(Double.longBitsToDouble((long) LONG.get(this.buffer, this.skip(8))));
                case Tag.TAG_BYTE_ARRAY -> {
                    final int length = this.length(1);
                    final int at = this.skip(length);
                    yield new ByteArrayTag(Arrays.copyOfRange(this.buffer, at, at + length));
                }
                case Tag.TAG_STRING -> StringTag.valueOf(this.string());
                case Tag.TAG_LIST -> this.list();
                case Tag.TAG_COMPOUND -> this.compound();
                case Tag.TAG_INT_ARRAY -> {
                    final int[] values = new int[this.length(4)];
                    final int at = this.skip(values.length * 4);
                    for (int i = 0; i < values.length; i++) {
                        values[i] = (int) INT.get(this.buffer, at + i * 4);
                    }
                    yield new IntArrayTag(values);
                }
                case Tag.TAG_LONG_ARRAY -> {
                    final long[] values = new long[this.length(8)];
                    final int at = this.skip(values.length * 8);
                    for (int i = 0; i < values.length; i++) {
                        values[i] = (long) LONG.get(this.buffer, at + i * 8);
                    }
                    yield new LongArrayTag(values);
                }
                default -> throw new IllegalStateException("Invalid tag type " + type);
            };
        }
    }
}
