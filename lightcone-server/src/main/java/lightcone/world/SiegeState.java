package lightcone.world;

import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * 一個世界的殭屍圍村進度。只由全域執行緒讀寫，區域分割或合併都不會中斷。
 *
 * <p>找村莊與生成殭屍需要讀取世界，由 {@link World} 送到所在的區域執行。
 */
public final class SiegeState {

    /** 讀寫世界的部分。 */
    public interface World {
        /** 從所有玩家中找出可以圍攻的村莊。之後要在全域執行緒以結果呼叫 {@code found}，沒有村莊時傳入 {@code null}。 */
        void search(Consumer<@Nullable Target> found);

        void spawnZombie(int x, int y, int z);
    }

    /** @param valid 這個位置是否真的能生成殭屍。找到村莊但沒有合適位置時是 {@code false}，那一晚不再尋找 */
    public record Target(int x, int y, int z, boolean valid) {}

    private boolean tonight;
    private boolean setUp;
    private int zombiesToSpawn;
    private int nextSpawnTime;
    private int spawnX;
    private int spawnY;
    private int spawnZ;
    private @Nullable Object search; // 進行中的搜尋；天亮後才送回來的結果要丟掉

    /** 每晚擲一次。 */
    public void roll(final boolean siege) {
        this.tonight = siege;
    }

    public void stop() {
        this.tonight = false;
        this.setUp = false;
        this.search = null;
    }

    public boolean isActive() {
        return this.tonight;
    }

    public void tick(final World world) {
        if (!this.tonight) {
            return;
        }
        if (!this.setUp) {
            if (this.search == null) {
                final Object current = new Object();
                this.search = current;
                world.search(target -> this.finishSearch(current, target));
            }
            if (!this.setUp) {
                return;
            }
        }

        if (this.nextSpawnTime > 0) {
            this.nextSpawnTime--;
            return;
        }
        this.nextSpawnTime = 2;
        if (this.zombiesToSpawn > 0) {
            world.spawnZombie(this.spawnX, this.spawnY, this.spawnZ);
            this.zombiesToSpawn--;
        } else {
            this.tonight = false;
        }
    }

    private void finishSearch(final Object current, final @Nullable Target target) {
        if (this.search != current) {
            return;
        }
        this.search = null;
        if (target == null) {
            return;
        }
        this.spawnX = target.x();
        this.spawnY = target.y();
        this.spawnZ = target.z();
        if (target.valid()) {
            this.nextSpawnTime = 0;
            this.zombiesToSpawn = 20;
        }
        this.setUp = true;
    }
}
