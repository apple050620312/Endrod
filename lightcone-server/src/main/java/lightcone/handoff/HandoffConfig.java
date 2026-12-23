package lightcone.handoff;

import lightcone.config.LightConeConfig;

/** {@code config/lightcone.yml} 的 {@code handoff}。第一次使用時固定下來，必須在讀取設定之後。 */
public final class HandoffConfig {

    private static final LightConeConfig.Handoff CONFIG = LightConeConfig.get().handoff;

    public static final boolean ENABLED = CONFIG.enabled();
    static final int CHUNK_LOADS_PER_ENTITY = CONFIG.chunkLoadsPerEntity();
    static final int CHUNK_LOADS_PER_WORLD = Math.max(CHUNK_LOADS_PER_ENTITY, CONFIG.chunkLoadsPerWorld());
    static final int MAX_CHUNKS_PER_MOVE = CONFIG.maxChunksPerMove();

    private HandoffConfig() {}
}
