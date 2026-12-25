package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.config.LightConeConfig;
import lightcone.event.TravelEvents;
import lightcone.region.CompactRegions;
import io.papermc.paper.event.inventory.PlayerBundleItemSelectEvent;
import io.papermc.paper.event.player.PlayerLecternPageChangeEvent;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.craftbukkit.inventory.CraftBlockInventoryHolder;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryHolder;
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
        final Container container = menu.slots.isEmpty() ? null : menu.slots.getFirst().container;
        final PluginCalls.Scope queued = PluginCalls.enterMenu(menu); // 選單或容器是外掛的類別
        if (queued == null) {
            return container == null ? null : enter(container);
        }
        try {
            final Lock lock = container == null ? null : lockOf(container);
            return lock == null ? new Use(queued, null) : enter(container, lock, queued);
        } catch (final Throwable failure) {
            PluginCalls.exit(queued);
            throw failure;
        }
    }

    /**
     * 處理玩家的點擊、配方手冊、選單按鈕等會搬動物品的操作之前呼叫，直到整次操作處理完。必須早於 {@code stillValid} 檢查。
     *
     * @return {@link #isRefused} 時不可以處理這次操作
     */
    public static Use enterClick(final ServerPlayer player) {
        PluginCalls.Scope queued = null;
        if (PluginTiers.mayReachOthers()) { // 原版指令也用協調器，但不能讓玩家打開別的區域的物品欄
            closeDetached(player);
            if (hasForeign(player)) {
                queued = stopHolders(player);
                if (queued == null) {
                    return REFUSED;
                }
            }
        }
        if (queued == null) {
            queued = PluginCalls.enterMenu(player.containerMenu); // 選單或容器是外掛的類別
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
            if (PluginTiers.mayReachOthers() && hasForeign(viewer)) {
                return false;
            }
            throw failure;
        }
    }

    /** 關閉交易畫面。通知村民可能晚一個 tick，這段時間別的玩家可能已經開始交易。 */
    public static void stopTrading(final Merchant merchant, final Entity viewer) {
        if (!PluginTiers.mayReachOthers() || merchant.getTradingPlayer() == viewer) {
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
        if (!PluginTiers.mayReachOthers() || !isForeign(container, viewer)) {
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
                later(holder, viewer, work);
                return;
            }
            now(holder, work);
        } else {
            later(holder, viewer, work);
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

    private static void later(final Object holder, final Entity viewer, final Runnable work) {
        switch (holder) {
            case final Entity entity -> {
                if (!entity.getBukkitEntity().taskScheduler.schedule(_ -> work.run(), _ -> {
                    work.run();
                    if (viewer instanceof final Player player) {
                        mark(player.containerMenu, entity, InventoryCloseEvent.Reason.UNLOADED); // 主人離開時名單裡還沒有這位玩家，不會有人請他關閉
                    }
                }, 1L)) {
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
        final Player player = (Player)((CraftEntity)viewer).getHandleRaw();
        if (player == holder || TickThread.isTickThreadFor(player)) {
            return false;
        }
        mark(player.containerMenu, holder, reason);
        return true;
    }

    /** 選單裡有主人的物品欄時做記號，由觀看者的區域關閉。已經有記號時保留第一個原因。 */
    private static void mark(final AbstractContainerMenu menu, final Object holder, final InventoryCloseEvent.Reason reason) {
        if (menu.lightcone$detached != null) {
            return;
        }
        for (final var slot : menu.slots) {
            if (belongsTo(slot.container, holder)) {
                menu.lightcone$detached = reason;
                return;
            }
        }
    }

    private static boolean belongsTo(final Container container, final Object holder) {
        return container instanceof final CompoundContainer pair
            ? belongsTo(pair.container1, holder) || belongsTo(pair.container2, holder)
            : holderOf(container) == holder;
    }

    /**
     * 標示支援的外掛在別的區域替玩家開畫面，而且沒有借用他的區域。Folia 不檢查區域，照樣會開；這時他本來就不在這裡，
     * 和開到一半被處理函式傳走不同。必須在觸發事件之前呼叫。
     */
    public static boolean opensFromElsewhere(final ServerPlayer player) {
        return !PluginContext.inPluginCode() && player.lightcone$leftRegion() && !NativeAccess.departedNow(PluginContext.current(), player.lightcone$departure);
    }

    /** 每個 tick 與每次操作畫面之前，由觀看者的區域呼叫。外掛可以重新打開同一個畫面，所以記號只用一次；沒關成功才留著。 */
    public static void closeDetached(final ServerPlayer viewer) {
        final PluginMeta owner = viewer.containerMenu.lightcone$pluginOwner();
        if (PluginTiers.isQueued(owner) && ActionHold.beforeAction(owner.getName()) && viewer.lightcone$leftRegion()) {
            return; // 排隊的外掛的畫面在關到一半時會等待，這段期間打開的新畫面會被當成舊的關掉，所以先等完再讀取
        }
        final AbstractContainerMenu menu = viewer.containerMenu;
        if (menu.lightcone$unfinished != null) {
            viewer.closeContainer(InventoryCloseEvent.Reason.UNKNOWN); // 事件已經觸發過，只會做完剩下的部分
            return;
        }
        InventoryCloseEvent.Reason reason = menu.lightcone$detached;
        if (reason == null && isLeftOpen(viewer, menu)) {
            reason = InventoryCloseEvent.Reason.UNLOADED;
        }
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

    /**
     * 打開畫面的同時，主人正好離開：主人的區域還不知道有人在看，沒有人做記號。他已經存檔，這時拿走物品就會多出一份。
     */
    static boolean isLeftOpen(final ServerPlayer viewer, final AbstractContainerMenu menu) {
        if (menu == viewer.inventoryMenu) {
            return false;
        }
        for (final var slot : menu.slots) {
            if (holderOf(slot.container) instanceof final Entity holder && holder != viewer && PluginReads.isGone(holder)) {
                return true;
            }
        }
        return false;
    }

    // ───── 傳送到同一個世界的其他區域 ─────

    /**
     * 傳送之後畫面能不能繼續開著。原版不會因為傳送而關閉，只在下一個 tick 發現離方塊太遠時才關；那種畫面到了別的區域就不能
     * 檢查，所以離開時先關閉。
     */
    public static boolean staysOpen(final ServerPlayer player) {
        if (!keeps(player)) {
            return false;
        }
        final AbstractContainerMenu menu = player.containerMenu;
        if (menu == player.inventoryMenu) {
            return true;
        }
        if (!(menu instanceof MerchantMenu)) {
            if (menu.checkReachable) {
                return false;
            }
            if (PluginTiers.mayReachOthers()) {
                return true; // 外掛打開的畫面，主人可以在別的區域
            }
        }
        for (final var slot : menu.slots) {
            if (hasOtherHolder(slot.container, player)) {
                return false;
            }
        }
        return true;
    }

    /** 傳送到同一個世界的其他區域時，這位玩家的畫面照原版處理。 */
    private static boolean keeps(final ServerPlayer player) {
        final LightConeConfig config = LightConeConfig.get();
        return config.travel.keepScreens() || player.lightcone$nearby && config.compat.likeCanvas();
    }

    /** CanvasMC 的區域比較大：目的地已經載入而且不太遠時，在它那裡不會離開區域。所以不能看我們有沒有換區域。 */
    private static boolean isNearby(final Entity root, final ServerLevel destination, final Vec3 to) {
        final ChunkPos from = root.chunkPosition();
        final int reach = CompactRegions.originalReach(destination);
        final int minX = Mth.floor(to.x - root.getBbWidth() / 2.0) - 3 >> 4, maxX = Mth.floor(to.x + root.getBbWidth() / 2.0) + 3 >> 4;
        final int minZ = Mth.floor(to.z - root.getBbWidth() / 2.0) - 3 >> 4, maxZ = Mth.floor(to.z + root.getBbWidth() / 2.0) + 3 >> 4;
        for (int x = minX; x <= maxX; ++x) {
            for (int z = minZ; z <= maxZ; ++z) {
                if (Math.max(Math.abs(x - from.x()), Math.abs(z - from.z())) > reach || destination.getChunkSource().getChunkAtIfLoadedImmediately(x, z) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 從 CanvasMC 換過來而且沒有開啟 {@code travel.keep-open-screens} 時，離開區域之前照它的做法關閉畫面：外掛收得到關閉的事件，用戶端也
     * 跟著關閉。Folia 只清掉伺服器這邊的紀錄，兩者都沒有。
     *
     * <p>同時記下這次傳送在 CanvasMC 那裡會不會離開區域，{@link lightcone.compat.CanvasTravel#left} 也用得到。
     *
     * <p>要在拆開騎乘關係之前呼叫。正在關閉的畫面由 {@link #beforeLeaving} 處理，不再觸發一次事件。
     *
     * @param to 目的地的座標；經由傳送門時是 {@code null}
     * @return {@code false} 代表處理函式把 {@code root} 移走了，這次傳送作廢
     */
    public static boolean closeForTravel(final Entity root, final ServerLevel destination, final Vec3 to) {
        final LightConeConfig config = LightConeConfig.get();
        final boolean closes = !config.travel.keepScreens() && config.compat.likeCanvas();
        if (!closes && !config.travel.loadingScreen()) {
            return true;
        }
        final boolean nearby = to != null && destination == root.level() && isNearby(root, destination, to);
        for (final Entity member : root.getSelfAndPassengers().toList()) {
            // 前一位的處理函式可能讓後面的人下來了
            if (!(member instanceof final ServerPlayer player) || player.getRootVehicle() != root || !TravelEvents.intact(player)) {
                continue;
            }
            player.lightcone$nearby = nearby;
            if (closes && !nearby && player.containerMenu != player.inventoryMenu && player.lightcone$closing == null) {
                player.closeContainer(InventoryCloseEvent.Reason.PLAYER);
                if (!TravelEvents.intact(root)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 有人正在看 {@code root} 的物品欄，或正在和牠交易。不論傳到多近的地方，CanvasMC 在傳送之前都先請他們關閉畫面；從它換過來而且沒有開啟
     * {@code travel.keep-open-screens} 時照做。
     *
     * @return {@code false} 代表處理函式把 {@code root} 移走了，這次傳送作廢
     */
    public static boolean closeViewers(final Entity root) {
        final LightConeConfig config = LightConeConfig.get();
        if (config.travel.keepScreens() || !config.compat.likeCanvas()) {
            return true;
        }
        final CraftEntity holder = root.getBukkitEntity();
        final List<HumanEntity> viewers = new ArrayList<>();
        if (holder instanceof final org.bukkit.inventory.Merchant merchant && merchant.getTrader() != null) {
            viewers.add(merchant.getTrader());
        }
        if (holder instanceof final InventoryHolder owner) {
            viewers.addAll(owner.getInventory().getViewers());
        }
        for (final HumanEntity viewer : viewers) {
            if (((CraftEntity)viewer).getHandleRaw() == root || detach(root, viewer, InventoryCloseEvent.Reason.CANT_USE)) {
                continue; // 自己的畫面已經處理過
            }
            viewer.closeInventory(InventoryCloseEvent.Reason.CANT_USE);
            if (!TravelEvents.intact(root)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasOtherHolder(final Container container, final ServerPlayer player) {
        if (container instanceof final CompoundContainer pair) {
            return hasOtherHolder(pair.container1, player) || hasOtherHolder(pair.container2, player);
        }
        final Object holder = holderOf(container);
        return holder != null && holder != player;
    }

    /** {@code holder} 正要移出世界，{@code viewer} 看著他的物品欄。 */
    public static boolean staysOpen(final Entity holder, final HumanEntity viewer) {
        if (holder instanceof final ServerPlayer dead && dead.lightcone$leavingDead) {
            return ((CraftEntity)viewer).getHandleRaw() == dead || PluginTiers.mayReachOthers(); // 關閉畫面會清掉死亡訊息，Paper 死亡後不關
        }
        return holder instanceof final ServerPlayer player && player.lightcone$movingInWorld && keeps(player)
            && (((CraftEntity)viewer).getHandleRaw() == player ? player.lightcone$keepsScreen : PluginTiers.mayReachOthers());
    }

    /** 原版在傳送之後才發現離得太遠。 */
    public static InventoryCloseEvent.Reason removalReason(final Entity holder) {
        return holder instanceof final ServerPlayer player && player.lightcone$movingInWorld && keeps(player)
            ? InventoryCloseEvent.Reason.CANT_USE : InventoryCloseEvent.Reason.UNLOADED;
    }

    /** 正在觸發關閉畫面的事件。處理函式可以再關一次或打開別的畫面，所以每次都是新的物件。 */
    public static final class Closing {

        /** 處理函式裡又關閉了一次時，外面那一次。 */
        private final Closing outer;
        /** 由伺服器關閉：要通知用戶端。用戶端自己關的不可以通知，否則會關掉它剛打開的其他畫面。 */
        private final boolean notify;
        /** 方塊已經卸載，不執行畫面的關閉動作。 */
        private final boolean unloaded;
        /** 正在同步傳送：回來之後其他區域都還停著，由 {@link #closed} 關完。 */
        private boolean returns;
        /** 離開之前已經處理完。玩家可能正由別的執行緒處理，不可以再讀他的畫面。 */
        private boolean left;
        /** 觸發事件的執行緒。 */
        private final Thread thread = Thread.currentThread();

        private Closing(final Closing outer, final boolean notify, final boolean unloaded) {
            this.outer = outer;
            this.notify = notify;
            this.unloaded = unloaded;
        }
    }

    /**
     * 觸發關閉畫面的事件。處理函式把玩家傳到別的區域時，在他能處理下一個封包之前就關完：外掛已經存下內容，這時畫面還開著
     * 的話，緊接著的點擊會再拿走一份。
     *
     * @param notify 是否通知用戶端
     * @param unloaded 方塊已經卸載，不執行畫面的關閉動作
     * @return 玩家已經離開，畫面也關完了，呼叫的一方不可以再處理
     */
    public static boolean closed(final ServerPlayer player, final InventoryCloseEvent.Reason reason, final boolean notify, final boolean unloaded) {
        if (!TickThread.isTickThread()) {
            // 觸發事件時本來就會這樣拒絕，但在那之前已經改到區域正在關閉的畫面
            throw new IllegalStateException("InventoryCloseEvent may only be triggered synchronously.");
        }
        final Closing unfinished = player.containerMenu.lightcone$unfinished;
        if (unfinished != null && !isFiring(player, unfinished)) {
            if (!player.lightcone$leftRegion()) {
                finish(player, player.containerMenu, unfinished, notify);
            }
            return true;
        }
        final Closing closing = new Closing(player.lightcone$closing, notify, unloaded);
        player.lightcone$closing = closing;
        try {
            CraftEventFactory.handleInventoryCloseEvent(player, reason);
        } finally {
            if (!closing.left) { // 離開之後，這個欄位可能正由別的區域使用
                player.lightcone$closing = closing.outer;
            }
        }
        if (!player.lightcone$leftRegion()) {
            player.containerMenu.lightcone$unfinished = null; // 傳走之後又回來了，由呼叫的一方關完
            return false;
        }
        if (!closing.left && keeps(player)) {
            finishClosing(player);
        }
        return true;
    }

    /** 事件還沒結束：處理函式把玩家傳走之後又關閉畫面時，照常再觸發一次事件。 */
    private static boolean isFiring(final ServerPlayer player, final Closing unfinished) {
        if (unfinished.thread != Thread.currentThread()) {
            return false;
        }
        for (Closing each = player.lightcone$closing; each != null; each = each.outer) {
            if (each == unfinished) {
                return true;
            }
        }
        return false;
    }

    /** 同步傳送：放下玩家之後會回到關閉畫面的地方，途中不會有別的執行緒處理他，所以不必提早關閉。 */
    static boolean teleportNow(final Entity entity, final BooleanSupplier teleport) {
        final Closing closing = entity instanceof final ServerPlayer player ? player.lightcone$closing : null;
        if (closing == null) {
            return teleport.getAsBoolean();
        }
        closing.returns = true;
        try {
            return teleport.getAsBoolean();
        } finally {
            closing.returns = false;
        }
    }

    /**
     * 玩家移出區域之前呼叫。之後他隨時可能由別的執行緒處理，所以正在關閉的畫面要先關完。
     *
     * @param sameWorld 前往別的世界時，離開的過程本來就會關閉
     */
    public static void beforeLeaving(final ServerPlayer player, final boolean sameWorld) {
        final Closing closing = player.lightcone$closing;
        if (closing == null) {
            return;
        }
        if (closing.returns) {
            // 目的地不一定能當場放下他，所以離開之前就要做記號。畫面和裡面的物品都留在他身上，不論接下來是關閉伺服器、離線還是死亡，
            // 都會先經過關閉畫面，物品才不會沒有人記得。關閉自己的背包也一樣：游標與合成格的物品要放回去
            if (sameWorld && keeps(player)) {
                player.containerMenu.lightcone$unfinished = closing;
            }
            return;
        }
        player.lightcone$closing = null;
        for (Closing each = closing; each != null; each = each.outer) {
            each.left = true;
        }
        if (sameWorld && keeps(player)) {
            finish(player, player.containerMenu, closing, true);
        }
    }

    /** 其他區域還停著時當場關完。目的地沒能當場放下他的話，他還在路上，由記號讓下一個處理他的區域關完。 */
    private static void finishClosing(final ServerPlayer player) {
        if (player.level() instanceof final ServerLevel world) {
            RegionAccess.visitHeld(world, player.chunkPosition().x(), player.chunkPosition().z(), () -> {
                final AbstractContainerMenu menu = player.containerMenu;
                final Closing unfinished = menu.lightcone$unfinished;
                if (unfinished != null && TickThread.isTickThreadFor(player)) {
                    finish(player, menu, unfinished, true);
                }
            });
        }
    }

    /** 事件之後的部分，順序和原本相同。 */
    private static void finish(final ServerPlayer player, final AbstractContainerMenu menu, final Closing closing, final boolean notify) {
        menu.lightcone$unfinished = null;
        menu.transferTo(player.inventoryMenu, player.getBukkitEntity());
        if (closing.notify && notify) {
            player.connection.send(new ClientboundContainerClosePacket(menu.containerId));
        }
        if (closing.unloaded) {
            player.containerMenu = player.inventoryMenu;
        } else {
            player.doCloseContainer();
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
