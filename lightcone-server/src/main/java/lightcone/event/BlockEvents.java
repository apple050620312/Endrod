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
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockSpreadEvent;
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

    /** 樹葉自然消失。沒有人監聽時視為沒有取消。 */
    public static boolean leavesDecayAllowed(final Level level, final BlockPos pos) {
        if (!heard(org.bukkit.event.block.LeavesDecayEvent.getHandlerList())) {
            return true;
        }
        final org.bukkit.event.block.LeavesDecayEvent event = new org.bukkit.event.block.LeavesDecayEvent(CraftBlock.at(level, pos));
        level.getCraftServer().getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    /**
     * 能否在這裡放置方塊。沒有人監聽時沿用原本的判斷。
     */
    public static boolean canBuild(
        final Level level,
        final BlockPos pos,
        final org.bukkit.entity.@Nullable Player player,
        final BlockState state,
        final boolean canBuild,
        final org.bukkit.inventory.EquipmentSlot hand
    ) {
        if (!heard(org.bukkit.event.block.BlockCanBuildEvent.getHandlerList())) {
            return canBuild;
        }
        final org.bukkit.event.block.BlockCanBuildEvent event = new org.bukkit.event.block.BlockCanBuildEvent(
            CraftBlock.at(level, pos), player, state.asBlockData(), canBuild, hand
        );
        level.getCraftServer().getPluginManager().callEvent(event);
        return event.isBuildable();
    }

    /**
     * 方塊收到遊戲事件。沒有人監聽時沿用原本的取消狀態。
     *
     * @return 這次接收被取消
     */
    public static boolean receiveGameEventCancelled(
        final net.minecraft.server.level.ServerLevel level,
        final net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
        final BlockPos destination,
        final Entity source,
        final boolean defaultCancel
    ) {
        if (!heard(org.bukkit.event.block.BlockReceiveGameEvent.getHandlerList())) {
            return defaultCancel;
        }
        final org.bukkit.event.block.BlockReceiveGameEvent bukkit = new org.bukkit.event.block.BlockReceiveGameEvent(
            org.bukkit.craftbukkit.CraftGameEvent.minecraftHolderToBukkit(event),
            CraftBlock.at(level, destination),
            source == null ? null : source.getBukkitEntity()
        );
        bukkit.setCancelled(defaultCancel);
        level.getCraftServer().getPluginManager().callEvent(bukkit);
        return bukkit.isCancelled();
    }

    /** 有外掛監聽方塊生長。{@code BlockFormEvent} 與 {@code BlockSpreadEvent} 有自己的清單，另外看。 */
    public static boolean growHeard() {
        return heard(BlockGrowEvent.getHandlerList());
    }

    /** 有外掛監聽方塊形成。{@code EntityBlockFormEvent} 沒有自己的清單，和這一份共用。 */
    public static boolean formHeard() {
        return heard(BlockFormEvent.getHandlerList());
    }

    /** 有外掛監聽方塊蔓延。 */
    public static boolean spreadHeard() {
        return heard(BlockSpreadEvent.getHandlerList());
    }

    /**
     * 遊戲事件送出前。沒有人監聽時沿用原本的半徑。
     *
     * @return 要使用的半徑；取消時是 null
     */
    public static @Nullable Integer gameEventRadius(
        final net.minecraft.server.level.ServerLevel level,
        final net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> gameEvent,
        final BlockPos center,
        final Entity source,
        final int radius
    ) {
        if (!heard(org.bukkit.event.world.GenericGameEvent.getHandlerList())) {
            return radius;
        }
        final org.bukkit.event.world.GenericGameEvent apiEvent = new org.bukkit.event.world.GenericGameEvent(
            org.bukkit.craftbukkit.CraftGameEvent.minecraftHolderToBukkit(gameEvent),
            org.bukkit.craftbukkit.util.CraftLocation.toBukkit(center, level),
            source == null ? null : source.getBukkitEntity(),
            radius,
            !org.bukkit.Bukkit.isPrimaryThread()
        );
        return apiEvent.callEvent() ? apiEvent.getRadius() : null;
    }
}
