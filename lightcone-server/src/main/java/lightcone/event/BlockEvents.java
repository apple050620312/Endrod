package lightcone.event;

import io.papermc.paper.event.entity.EntityInsideBlockEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.jspecify.annotations.Nullable;

/**
 * 方塊相關的事件。沒有外掛監聽時不建立事件，結果和觸發後沒有人取消相同。
 */
public final class BlockEvents {

    private BlockEvents() {}

    private static boolean heard(final org.bukkit.event.HandlerList handlers) {
        return handlers.getRegisteredListeners().length != 0;
    }

    /**
     * 實體進入方塊。沒有外掛監聽時視為沒有取消。
     *
     * @return 可以繼續這個方塊原本的效果
     */
    public static boolean insideBlockAllowed(final Entity entity, final Level level, final BlockPos pos) {
        if (!heard(EntityInsideBlockEvent.getHandlerList())) {
            return true;
        }
        return new EntityInsideBlockEvent(entity.getBukkitEntity(), CraftBlock.at(level, pos)).callEvent();
    }

    /**
     * 實體踩到或撞到方塊。沒有外掛監聽時視為沒有取消。
     *
     * @return 可以繼續這個方塊原本的效果
     */
    public static boolean interactAllowed(final Entity entity, final Level level, final BlockPos pos) {
        return interactAllowed(entity, CraftBlock.at(level, pos));
    }

    /** 和 {@link #interactAllowed(Entity, Level, BlockPos)} 相同，呼叫端已經有方塊時使用。 */
    public static boolean interactAllowed(final Entity entity, final org.bukkit.block.Block block) {
        if (!heard(EntityInteractEvent.getHandlerList())) {
            return true;
        }
        return new EntityInteractEvent(entity.getBukkitEntity(), block).callEvent();
    }

    /**
     * 液體流到相鄰方塊。沒有外掛監聽時視為沒有取消。
     *
     * @return 可以流過去
     */
    public static boolean fromToAllowed(final Level level, final BlockPos pos, final BlockFace face) {
        if (!heard(BlockFromToEvent.getHandlerList())) {
            return true;
        }
        return new BlockFromToEvent(CraftBlock.at(level, pos), face).callEvent();
    }

    /**
     * 方塊移到另一格，例如龍蛋傳送。處理函式可以改目的地。
     *
     * @return 實際目的地；取消時是 null
     */
    public static org.bukkit.block.@Nullable Block fromTo(final org.bukkit.block.Block from, final org.bukkit.block.Block to) {
        if (!heard(BlockFromToEvent.getHandlerList())) {
            return to;
        }
        final BlockFromToEvent event = new BlockFromToEvent(from, to);
        return event.callEvent() ? event.getToBlock() : null;
    }

    /**
     * 液體高度改變。沒有人監聽時沿用算出來的方塊。
     *
     * @return 要寫入的方塊；取消時是 null
     */
    public static @Nullable BlockState fluidLevel(final Level level, final BlockPos pos, final BlockState proposed) {
        if (!heard(FluidLevelChangeEvent.getHandlerList())) {
            return proposed;
        }
        final FluidLevelChangeEvent event = CraftEventFactory.callFluidLevelChangeEvent(level, pos, proposed);
        return event.isCancelled() ? null : ((CraftBlockData) event.getNewData()).getState();
    }
}
