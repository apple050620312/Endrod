package io.github.apple050620312.lightcone.benchmark.scenario;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * 一個區塊裡應有的方塊。{@code floor} 為 {@code true} 時，連同地面與地面上方數層一起指定，
 * 沒有列出的位置是草地或空氣，這樣多出來的方塊也會被發現。
 */
public final class ChunkPlan {

    /** 預設超平坦世界最上層草地的高度。 */
    public static final int GROUND_Y = -61;
    static final int CLEAR_LAYERS = 3;
    static final String FLOOR = "minecraft:grass_block[snowy=false]";
    static final String AIR = "minecraft:air";
    /** 裝置運作時會自己改變的屬性，不列入雜湊。 */
    private static final Set<String> DYNAMIC = Set.of("powered", "locked", "enabled", "occupied");

    @FunctionalInterface
    public interface BlockReader {
        String blockData(int x, int y, int z);
    }

    /** {@code difference} 是第一個不符的位置，完全相符時為 {@code null}。 */
    public record Scan(String digest, String difference) {}

    private final int chunkX;
    private final int chunkZ;
    private boolean floor;
    private final TreeMap<BlockPos, String> blocks = new TreeMap<>();

    ChunkPlan(final int chunkX, final int chunkZ) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    public int chunkX() {
        return this.chunkX;
    }

    public int chunkZ() {
        return this.chunkZ;
    }

    public boolean floor() {
        return this.floor;
    }

    void requireFloor() {
        this.floor = true;
    }

    void put(final BlockPos pos, final String data) {
        final String old = this.blocks.put(pos, data);
        if (old != null && !old.equals(data)) {
            throw new IllegalArgumentException("布置重疊：" + pos + " 同時是 " + old + " 與 " + data);
        }
    }

    boolean occupied(final BlockPos pos) {
        return this.blocks.containsKey(pos);
    }

    /** 要放置與檢查的所有位置，順序固定。 */
    public SortedMap<BlockPos, String> expected() {
        if (!this.floor) {
            return Collections.unmodifiableSortedMap(this.blocks);
        }
        final TreeMap<BlockPos, String> out = new TreeMap<>();
        for (int y = GROUND_Y; y <= GROUND_Y + CLEAR_LAYERS; ++y) {
            for (int z = 0; z < 16; ++z) {
                for (int x = 0; x < 16; ++x) {
                    out.put(new BlockPos(this.chunkX * 16 + x, y, this.chunkZ * 16 + z), y == GROUND_Y ? FLOOR : AIR);
                }
            }
        }
        out.putAll(this.blocks);
        return out;
    }

    public Scan scan(final BlockReader reader) {
        final MessageDigest digest = sha256();
        digest.update((this.chunkX + "," + this.chunkZ + "\n").getBytes(StandardCharsets.UTF_8));
        final Map<String, String> cache = new HashMap<>();
        String difference = null;
        for (final Map.Entry<BlockPos, String> entry : this.expected().entrySet()) {
            final BlockPos pos = entry.getKey();
            final String actual = cache.computeIfAbsent(reader.blockData(pos.x(), pos.y(), pos.z()), ChunkPlan::normalize);
            digest.update(actual.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '\n');
            if (difference == null && !actual.equals(cache.computeIfAbsent(entry.getValue(), ChunkPlan::normalize))) {
                difference = "(" + pos.x() + ", " + pos.y() + ", " + pos.z() + ") 應為 " + entry.getValue() + "，實際是 " + actual;
            }
        }
        return new Scan(HexFormat.of().formatHex(digest.digest()), difference);
    }

    static String combine(final List<String> digests) {
        final MessageDigest digest = sha256();
        digest.update("lightcone-bench-structure-1\n".getBytes(StandardCharsets.UTF_8));
        for (final String part : digests) {
            digest.update((part + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String normalize(final String data) {
        final int open = data.indexOf('[');
        if (open < 0) {
            return data;
        }
        final List<String> kept = new ArrayList<>();
        for (final String property : data.substring(open + 1, data.length() - 1).split(",")) {
            if (!DYNAMIC.contains(property.substring(0, property.indexOf('=')))) {
                kept.add(property);
            }
        }
        final String[] sorted = kept.toArray(String[]::new);
        Arrays.sort(sorted);
        return data.substring(0, open) + (sorted.length == 0 ? "" : "[" + String.join(",", sorted) + "]");
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
