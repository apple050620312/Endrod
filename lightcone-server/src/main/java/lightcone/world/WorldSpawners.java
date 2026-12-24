package lightcone.world;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * 流浪商人、掠奪者巡邏隊、夜魅、貓與殭屍圍村：每個世界只有一份倒數與機率。{@code special-mobs-per-world} 關閉時由各區域自己計時。
 *
 * <p>倒數與抽籤都在全域執行緒，結果不受區域數量與分合影響。
 */
public final class WorldSpawners {

    private WorldSpawners() {}

    /** 只由全域 tick 呼叫，每前進一個遊戲刻呼叫一次。條件與單一執行緒時相同。 */
    public static void tick(final ServerLevel level) {
        if (!level.lightcone$settings.specialMobsPerWorld || level.isDebug() || !level.tickRateManager().runsNormally() || !level.paperConfig().unsupportedSettings.ticking.chunks) {
            return;
        }
        if (level.getGameRules().get(GameRules.SPAWN_MOBS) && !level.players().isEmpty()) {
            level.tickCustomSpawners(level.getChunkSource().spawnEnemies);
        }
    }
}
