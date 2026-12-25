package lightcone.event;

import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.bukkit.craftbukkit.block.CraftBlock;

/**
 * 方塊相關的事件。沒有外掛監聽時不建立事件，結果和觸發後沒有人取消相同。
 */
public final class BlockEvents {

    private BlockEvents() {}

    /**
     * 實體進入方塊。沒有外掛監聽時視為沒有取消。
     *
     * @return 可以繼續這個方塊原本的效果
     */
    public static boolean insideBlockAllowed(final Entity entity, final Level level, final BlockPos pos) {
        if (EntityInsideBlockEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return true;
        }
        return new EntityInsideBlockEvent(entity.getBukkitEntity(), CraftBlock.at(level, pos)).callEvent();
    }
}
