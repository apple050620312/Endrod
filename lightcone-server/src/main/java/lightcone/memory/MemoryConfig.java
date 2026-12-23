package lightcone.memory;

import lightcone.config.LightConeConfig;

/** {@code config/lightcone.yml} 的 {@code memory}。第一次使用時固定下來，必須在讀取設定之後。 */
public final class MemoryConfig {

    private static final LightConeConfig.Memory CONFIG = LightConeConfig.get().memory;

    public static final boolean SHARED_ADVANCEMENTS = CONFIG.sharedAdvancements();
    public static final boolean COMPACT_SECTIONS = CONFIG.compactSections();
    public static final boolean LAZY_RANDOM_TICK_INDEX = CONFIG.lazyRandomTickIndex();
    public static final boolean SKIP_UNREAD_RANGES = CONFIG.skipUnreadRanges();
    public static final boolean TRACK_OFFLINE_PLAYERS = CONFIG.trackOfflinePlayers();

    private MemoryConfig() {}
}
