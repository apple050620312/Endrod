package lightcone.entity;

import lightcone.config.LightConeConfig;

/**
 * 減少大量生物時重複計算的開關，來自 {@code entities} 與 {@code parallel} 設定。
 *
 * <p>這些位置每個 tick 會經過上萬次，所以啟動時就固定成常數，關閉的路徑不會留下任何成本。
 */
public final class EntitySwitches {

    private static final LightConeConfig.Entities CONFIG = LightConeConfig.get().entities;

    public static final boolean sectionBoxes = CONFIG.sectionBoxes();
    public static final boolean sensorSort = CONFIG.sensorSort();
    public static final boolean targetSearch = CONFIG.targetSearch();
    public static final boolean brainSteps = CONFIG.brainSteps();
    public static final boolean poiSearch = CONFIG.poiSearch();
    public static final boolean pathfinding = LightConeConfig.get().parallel.pathfinding();

    private EntitySwitches() {}
}
