package io.github.apple050620312.lightcone.benchmark.metrics;

/** 把世界編號與 region 編號壓成一個 long，讓熱路徑不必配置物件。 */
public final class RegionKeys {

    /** 不在任何已知的 region 內。 */
    public static final long NONE = -1L;
    /** 沒有 region 的伺服器。 */
    public static final long SERVER = -2L;

    private static final int WORLD_SHIFT = 48;
    private static final long ID_MASK = (1L << WORLD_SHIFT) - 1L;

    private RegionKeys() {
    }

    public static long of(final int world, final long region) {
        return ((long) world << WORLD_SHIFT) | (region & ID_MASK);
    }

    public static String format(final long key) {
        if (key == SERVER) {
            return "server";
        }
        if (key < 0L) {
            throw new IllegalArgumentException("不是有效的 region：" + key);
        }
        return "w" + (key >>> WORLD_SHIFT) + ":" + (key & ID_MASK);
    }
}
