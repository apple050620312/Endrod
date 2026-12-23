package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.event.inventory.PlayerBundleItemSelectEvent;
import io.papermc.paper.event.player.PlayerLecternPageChangeEvent;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.inventory.CraftBlockInventoryHolder;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.plugin.RegisteredListener;

/**
 * 外掛建立的物品欄不屬於任何區域，不同區域的玩家可以同時打開同一個。每個物品欄有一把鎖，一次點擊（包含事件的監聽者）
 * 從頭到尾都拿著，所以兩次點擊不會交錯，物品不會多出或消失。
 *
 * <p>排隊的外掛還會在點擊以外的地方分好幾步讀寫，鎖擋不住，所以有別的區域的玩家正在看的時候改為停住其他區域。順序一定是
 * 先取得權杖再上鎖。
 *
 * <p>有主人的物品欄（玩家、箱子、礦車）由主人的區域使用，不需要鎖。排隊的外掛可以讓別的區域的玩家打開它，之後的點擊由
 * 核心在觀看者的區域處理，所以同樣停住其他區域。只有標示支援區域執行緒的外掛時不做這件事。
 */
public final class SharedInventories {

    /** 沒有固定擁有者的物品欄。 */
    public interface Shared {

        Lock lightcone$lock();
    }

    /** 監聽者可以在點擊某個物品欄的途中打開另一個，所以兩條執行緒可能互相等對方的鎖。 */
    public static final class Lock extends ReentrantLock {

        /** 正在等哪一把鎖。讀寫與「確認沒有繞成一圈」都要在同一次持有內完成。 */
        private static final Map<Thread, Lock> WAITING = new HashMap<>();

        /**
         * @return 是否真的拿到。會互相等待時回傳 false，而且可以直接使用：拿著鎖的人要等目前執行緒做完才會動，而它停在
         *     監聽者或 API 呼叫裡，不會有改到一半的格子
         */
        private boolean acquire() {
            if (this.tryLock()) {
                return true;
            }
            final Thread me = Thread.currentThread();
            synchronized (WAITING) {
                if (this.tryLock()) {
                    return true;
                }
                if (this.waitsFor(me)) {
                    return false;
                }
                WAITING.put(me, this);
            }
            try {
                this.lock();
            } finally {
                synchronized (WAITING) {
                    WAITING.remove(me);
                }
            }
            return true;
        }

        private boolean waitsFor(final Thread me) {
            Lock lock = this;
            // 剛拿到鎖的人可能還沒從表裡移除，會看到它等自己，所以要限制步數
            for (int i = 0; lock != null && i <= WAITING.size(); ++i) {
                final Thread owner = lock.getOwner();
                if (owner == me) {
                    return true;
                }
                lock = WAITING.get(owner);
            }
            return false;
        }
    }

    /** 使用中的物品欄，必須由同一條執行緒關閉。 */
    public static final class Use implements AutoCloseable {

        private final PluginCalls.Scope queued;
        private final Lock lock;

        private Use(final PluginCalls.Scope queued, final Lock lock) {
            this.queued = queued;
            this.lock = lock;
        }

        @Override
        public void close() {
            if (this.lock != null) {
                this.lock.unlock();
            }
            PluginCalls.exit(this.queued);
        }
    }

    /** 持有鎖的期間會觸發的事件。 */
    private static final HandlerList[] EVENTS = {
        InventoryClickEvent.getHandlerList(),
        InventoryDragEvent.getHandlerList(),
        PlayerDropItemEvent.getHandlerList(),
        PlayerBundleItemSelectEvent.getHandlerList(),
        com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent.getHandlerList(),
        org.bukkit.event.player.PlayerRecipeBookClickEvent.getHandlerList(),
        PlayerLecternPageChangeEvent.getHandlerList(),
        PlayerTakeLecternBookEvent.getHandlerList(),
    };

    private static final String FOREIGN_CLICK = "（點擊別的區域的物品欄）";
    private static final int MAX_ATTEMPTS = 20;
    /** 一直等不到容器的主人，或玩家已經離線，這次點擊放棄。 */
    private static final Use REFUSED = new Use(null, null);

    private SharedInventories() {}

    /** 有固定擁有者的物品欄回傳 {@code null}。漏斗、熔爐等種類雖然是方塊實體，但沒有放在世界裡，座標沒有意義。 */
    public static Lock lockOf(final Container container) {
        return switch (container) {
            case final Shared shared -> shared.lightcone$lock();
            case final BlockEntity block -> block.lightcone$lock;
            case final LecternBlockEntity.LecternInventory lectern -> lectern.getLectern().lightcone$lock;
            default -> null;
        };
    }

    /** 一次要讀寫好幾格之前呼叫。有固定擁有者的物品欄回傳 {@code null}。 */
    public static Use enter(final Container container) {
        final Lock lock = lockOf(container);
        return lock == null ? null : enter(container, lock, null);
    }

    /** 核心讀取選單的內容、準備送給玩家之前呼叫。 */
    public static Use enter(final AbstractContainerMenu menu) {
        return menu.slots.isEmpty() ? null : enter(menu.slots.getFirst().container);
    }

    /**
     * 處理玩家的點擊、配方書、選單按鈕等會搬動物品的操作之前呼叫，直到整次操作處理完。必須早於 {@code stillValid} 檢查。
     *
     * @return {@link #isRefused} 時不可以處理這次操作
     */
    public static Use enterClick(final ServerPlayer player) {
        PluginCalls.Scope queued = null;
        if (PluginTiers.hasQueued()) { // 只有排隊的外掛能讓玩家打開別的區域的物品欄；原版指令也用協調器，不可以算在內
            closeDetached(player);
            if (hasForeign(player)) {
                queued = stopHolders(player);
                if (queued == null) {
                    return REFUSED;
                }
            }
        }
        final AbstractContainerMenu menu = player.containerMenu;
        final Container container = menu.slots.isEmpty() ? null : menu.slots.getFirst().container;
        final Lock lock = container == null ? null : lockOf(container);
        if (lock == null) {
            return queued == null ? null : new Use(queued, null);
        }
        final String plugin = queued == null && PluginTiers.hasQueued() ? queuedListener() : null;
        if (plugin != null) {
            queued = PluginCalls.begin(plugin, false);
        }
        try {
            return enter(container, lock, queued);
        } catch (final Throwable failure) {
            PluginCalls.exit(queued);
            throw failure;
        }
    }

    /** 外掛透過 API 取用任何物品欄之前呼叫。 */
    public static void beforeAccess(final Container container) {
        if (!PluginTiers.isActive()) {
            return;
        }
        final Lock lock = lockOf(container);
        if (lock == null) {
            RegionAccess.beforeInventory(container);
        } else {
            stopOtherViewers(container, lock);
        }
    }

    public static boolean isRefused(final Use use) {
        return use == REFUSED;
    }

    // ───── 有主人的物品欄 ─────

    /** 選單裡只要有一個容器的主人不在目前區域，整次點擊都要停住其他區域。 */
    private static boolean hasForeign(final ServerPlayer viewer) {
        final AbstractContainerMenu menu = viewer.containerMenu;
        if (menu == viewer.inventoryMenu) {
            return false;
        }
        Container last = null;
        for (int i = 0, size = menu.slots.size(); i < size; ++i) {
            final Container container = menu.slots.get(i).container;
            if (container != last) {
                last = container;
                if (isForeign(container, viewer)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isForeign(final Container container, final Entity viewer) {
        if (container instanceof final CompoundContainer pair) {
            return isForeign(pair.container1, viewer) || isForeign(pair.container2, viewer);
        }
        return switch (holderOf(container)) {
            case final Entity entity -> entity != viewer && !TickThread.isTickThreadFor(entity);
            case final BlockEntity block -> !TickThread.isTickThreadFor(block.getLevel(), block.getBlockPos());
            case final CraftBlock block -> block.getLevel() instanceof final ServerLevel world && !TickThread.isTickThreadFor(world, block.getPosition());
            case null, default -> false;
        };
    }

    /** 物品欄屬於哪個實體或方塊，它的區域會直接使用內容。外掛建立的物品欄雖然可以指定主人，但內容不屬於任何區域。
     * 沒有放在世界裡的方塊實體，例如方塊的快照，打開時會補上世界，之後當成在那個座標；只有原生外掛時和原本相同，不處理。 */
    private static Object holderOf(final Container container) {
        return switch (container) {
            case final Inventory inventory -> inventory.player;
            case final Shared _ -> null;
            case final BlockEntity block -> block.lightcone$lock == null && block.getLevel() instanceof ServerLevel ? block : null;
            case final LecternBlockEntity.LecternInventory lectern -> holderOf(lectern.getLectern());
            case final Entity entity -> entity;
            default -> switch (container.getOwner()) {
                case final CraftEntity entity -> entity.getHandleRaw();
                case final CraftBlockInventoryHolder block -> block.getBlock();
                case null, default -> null;
            };
        };
    }

    private static Object holderOf(final LecternBlockEntity lectern) {
        return lectern.lightcone$lock == null && lectern.getLevel() instanceof ServerLevel ? lectern : null;
    }

    /**
     * 停住選單裡每個容器的主人。等待期間選單可能換掉、玩家可能被移走，所以回來之後才讀取選單。這時還沒有動到任何東西，
     * 對方做到一半而且等不到時可以全部放開再試一次。
     *
     * @return null 表示放棄這次操作：一直等不到，已經把正確的內容重送給玩家；或玩家已經離線
     */
    private static PluginCalls.Scope stopHolders(final ServerPlayer viewer) {
        for (int attempt = 1; ; ++attempt) {
            final PluginCalls.Scope scope = PluginCalls.begin(FOREIGN_CLICK, true);
            try {
                RegionAccess.beforeEntity(viewer);
                if (viewer.isRemoved() || viewer.hasDisconnected()) {
                    PluginCalls.exit(scope);
                    return null; // 等待期間被移到別的區域，並在那裡離線存檔
                }
                // 處理封包之前已經持有權杖時，begin 不會取得獨占；沒有區域的位置，stopHolder 也不會取得
                RegionAccess.claimShared();
                closeDetached(viewer);
                final AbstractContainerMenu menu = viewer.containerMenu;
                Container last = null;
                for (final var slot : menu.slots) {
                    if (slot.container != last) {
                        last = slot.container;
                        stopHolder(last);
                    }
                }
                // 等待期間主人可能已經存檔並離開，這時的內容不可以再動
                if (viewer.containerMenu != menu || menu.lightcone$detached != null) {
                    throw new CrossRegionConflictException(FOREIGN_CLICK, "等待期間物品欄的主人離開，或畫面換掉了");
                }
                return scope;
            } catch (final CrossRegionConflictException _) {
                try {
                    if (attempt == MAX_ATTEMPTS) {
                        resend(viewer);
                        return null;
                    }
                } finally {
                    PluginCalls.exit(scope);
                }
                RegionAccess.safepoint(); // 連同處理封包之前取得的權杖一起放開，重試時由 begin 重新取得
            } catch (final Throwable failure) {
                PluginCalls.exit(scope);
                throw failure;
            }
        }
    }

    /** 用戶端已經照自己的預測改了畫面。主人可能同時在改內容，讀到一半時再讀一次。 */
    private static void resend(final ServerPlayer viewer) {
        for (int i = 0; i < 3; ++i) {
            try {
                viewer.containerMenu.sendAllDataToRemote();
                return;
            } catch (final RuntimeException _) {
            }
        }
    }

    /**
     * 每個 tick 把選單的變化送給玩家。不為此停住別的區域，所以主人同時在改內容時可能讀到一半而丟出例外；不可以因此讓
     * 觀看者斷線。
     *
     * @return 是否送完；沒有送完就下個 tick 再送
     */
    public static boolean broadcastChanges(final ServerPlayer viewer) {
        try {
            viewer.containerMenu.broadcastChanges();
            return true;
        } catch (final RuntimeException failure) {
            if (PluginTiers.hasQueued() && hasForeign(viewer)) {
                return false;
            }
            throw failure;
        }
    }

    /** 關閉交易畫面。通知村民可能晚一個 tick，這段時間別的玩家可能已經開始交易。 */
    public static void stopTrading(final Merchant merchant, final Entity viewer) {
        if (!PluginTiers.hasQueued() || merchant.getTradingPlayer() == viewer) {
            merchant.setTradingPlayer(null);
        }
    }

    /** 只取得，不換目前區域：點擊的其他部分，例如丟出物品，屬於觀看者的區域。 */
    private static void stopHolder(final Container container) {
        if (container instanceof final CompoundContainer pair) {
            stopHolder(pair.container1);
            stopHolder(pair.container2);
            return;
        }
        switch (holderOf(container)) {
            case final Entity entity -> PluginReads.beforeEntity(entity);
            case final BlockEntity block -> beforeRead(block.getLevel(), block.getBlockPos());
            case final CraftBlock block -> beforeRead(block.getLevel(), block.getPosition());
            case null, default -> {}
        }
    }

    private static void beforeRead(final Object level, final BlockPos pos) {
        if (level instanceof final ServerLevel world) {
            RegionAccess.beforeRead(world, pos.getX() >> 4, pos.getZ() >> 4);
        }
    }

    /**
     * 開關畫面時通知容器，例如觀看名單與箱蓋。主人在別的區域時交給他的區域處理。關閉可能發生在處理玩家的途中（死亡、傳送、
     * 離線），所以不在外掛程式碼內時不停住其他區域，改為稍後執行。
     */
    public static void atHolder(final Container container, final Entity viewer, final Runnable work) {
        if (!PluginTiers.hasQueued() || !isForeign(container, viewer)) {
            work.run();
            return;
        }
        final Object holder = presentHolder(container);
        if (holder == null) {
            work.run();
            return;
        }
        if (PluginContext.inPluginCode()) {
            try {
                stopHolder(container);
            } catch (final CrossRegionConflictException _) {
                later(holder, work);
                return;
            }
            now(holder, work);
        } else {
            later(holder, work);
        }
    }

    /** 大箱子可能只拆掉一半，另一半仍由它的區域使用。都不在世界裡時回傳 null。 */
    private static Object presentHolder(final Container container) {
        if (container instanceof final CompoundContainer pair) {
            final Object first = presentHolder(pair.container1);
            return first != null ? first : presentHolder(pair.container2);
        }
        final Object holder = holderOf(container);
        return (holder instanceof final Entity entity ? PluginReads.isGone(entity) : holder instanceof final BlockEntity block && block.isRemoved())
            ? null : holder;
    }

    private static void now(final Object holder, final Runnable work) {
        switch (holder) {
            case final BlockEntity block -> visit((ServerLevel)block.getLevel(), block.getBlockPos(), work);
            case final CraftBlock block -> visit((ServerLevel)block.getLevel(), block.getPosition(), work);
            case null, default -> work.run();
        }
    }

    private static void visit(final ServerLevel world, final BlockPos pos, final Runnable work) {
        RegionAccess.visit(world, pos.getX() >> 4, pos.getZ() >> 4, () -> {
            work.run();
            return null;
        });
    }

    private static void later(final Object holder, final Runnable work) {
        switch (holder) {
            case final Entity entity -> {
                if (!entity.getBukkitEntity().taskScheduler.schedule(_ -> work.run(), _ -> work.run(), 1L)) {
                    work.run();
                }
            }
            case final BlockEntity block -> later((ServerLevel)block.getLevel(), block.getBlockPos(), work);
            case final CraftBlock block -> later((ServerLevel)block.getLevel(), block.getPosition(), work);
            case null, default -> work.run();
        }
    }

    private static void later(final ServerLevel world, final BlockPos pos, final Runnable work) {
        RegionizedServer.getInstance().taskQueue.queueTickTaskQueue(world, pos.getX() >> 4, pos.getZ() >> 4, work);
    }

    /**
     * 物品欄的主人離開世界、要關上觀看者的畫面時呼叫。觀看者在別的區域時只做記號，由他的區域關閉：游標上的物品與選單都
     * 屬於他。主人可能已經存檔，所以做了記號之後的點擊不可以再有作用。
     *
     * @return 觀看者在別的區域，不用再處理
     */
    public static boolean detach(final Object holder, final HumanEntity viewer, final InventoryCloseEvent.Reason reason) {
        if (!PluginTiers.hasQueued()) {
            return false;
        }
        final Player player = (Player)((CraftEntity)viewer).getHandleRaw();
        if (player == holder || TickThread.isTickThreadFor(player)) {
            return false;
        }
        final AbstractContainerMenu menu = player.containerMenu;
        for (final var slot : menu.slots) {
            if (belongsTo(slot.container, holder)) {
                menu.lightcone$detached = reason;
                break;
            }
        }
        return true;
    }

    private static boolean belongsTo(final Container container, final Object holder) {
        return container instanceof final CompoundContainer pair
            ? belongsTo(pair.container1, holder) || belongsTo(pair.container2, holder)
            : holderOf(container) == holder;
    }

    /** 每個 tick 與每次點擊之前，由觀看者的區域呼叫。外掛可以重新打開同一個畫面，所以記號只用一次；沒關成功才留著。 */
    public static void closeDetached(final ServerPlayer viewer) {
        final AbstractContainerMenu menu = viewer.containerMenu;
        final InventoryCloseEvent.Reason reason = menu.lightcone$detached;
        if (reason != null) {
            menu.lightcone$detached = null;
            try {
                viewer.closeContainer(reason);
            } finally {
                if (viewer.containerMenu == menu) {
                    menu.lightcone$detached = reason;
                }
            }
        }
    }

    // ───── 沒有主人的物品欄 ─────

    private static Use enter(final Container container, final Lock lock, final PluginCalls.Scope queued) {
        if (PluginTiers.isActive()) {
            stopOtherViewers(container, lock);
        }
        return new Use(queued, lock.acquire() ? lock : null);
    }

    private static void stopOtherViewers(final Container container, final Lock lock) {
        if (!PluginContext.inPluginCode() || lock.isHeldByCurrentThread()) {
            return;
        }
        for (final HumanEntity viewer : container.getViewers()) {
            if (!TickThread.isTickThreadFor(((CraftEntity)viewer).getHandleRaw())) {
                RegionAccess.claimShared();
                return;
            }
        }
    }

    private static String queuedListener() {
        for (final HandlerList handlers : EVENTS) {
            for (final RegisteredListener listener : handlers.getRegisteredListeners()) {
                if (PluginTiers.isQueued(listener)) {
                    return listener.getPlugin().getName();
                }
            }
        }
        return null;
    }
}
