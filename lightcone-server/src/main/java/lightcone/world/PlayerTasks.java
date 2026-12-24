package lightcone.world;

import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** 由全域執行緒選出玩家後，把需要讀寫世界的部分交給玩家所在的區域。 */
public final class PlayerTasks {

    private PlayerTasks() {}

    /**
     * 在玩家所在區域的下一個 tick 執行 {@code task}；由區域自己計時的話，當場執行。
     *
     * @param missed 玩家在執行前離線或換了世界時改執行這個，可能在任何執行緒上，不可以碰世界。
     *               {@code task} 與 {@code missed} 剛好會執行其中一個
     */
    public static void run(final ServerLevel level, final ServerPlayer player, final Consumer<ServerPlayer> task, final Runnable missed) {
        if (!level.lightcone$settings.specialMobsPerWorld) {
            task.accept(player); // 由區域自己計時，選出的玩家就在這個區域
            return;
        }
        final boolean scheduled = player.getBukkitEntity().taskScheduler.schedule((final Entity entity) -> {
            if (entity instanceof ServerPlayer current && current.level() == level) {
                task.accept(current);
            } else {
                missed.run();
            }
        }, (final Entity retired) -> missed.run(), 1L);
        if (!scheduled) {
            missed.run();
        }
    }

    public static void run(final ServerLevel level, final ServerPlayer player, final Consumer<ServerPlayer> task) {
        run(level, player, task, () -> {});
    }
}
