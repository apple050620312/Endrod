package lightcone.world;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.WanderingTraderData;
import org.jspecify.annotations.Nullable;

/** 流浪商人、巡邏隊、夜魅與貓的倒數。整個世界共用一份，或在 {@code special-mobs-per-world} 關閉時每個區域一份。 */
public final class SpawnTimers {

    public int cat;
    public int patrol;
    public int phantom;
    /** {@link Integer#MIN_VALUE} 代表還沒有依設定初始化。 */
    public int trader = Integer.MIN_VALUE;
    /** 流浪商人的機率。整個世界共用時會存檔，每個區域一份時不會。 */
    public @Nullable WanderingTraderData traderData;

    /** @param shared 整個世界共用的那一份 */
    public static SpawnTimers of(final ServerLevel level, final SpawnTimers shared) {
        return level.lightcone$settings.specialMobsPerWorld ? shared : level.getCurrentWorldData().lightcone$spawnTimers;
    }

    public void merge(final SpawnTimers from) {
        this.cat = Math.max(from.cat, this.cat);
        this.patrol = Math.max(from.patrol, this.patrol);
        this.phantom = Math.max(from.phantom, this.phantom);
    }

    /** 分割出來的區域沿用倒數；流浪商人重新開始。 */
    public void split(final SpawnTimers from) {
        this.cat = from.cat;
        this.patrol = from.patrol;
        this.phantom = from.phantom;
    }
}
