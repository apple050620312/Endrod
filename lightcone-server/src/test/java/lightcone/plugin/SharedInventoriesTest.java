package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.threadedregions.EntityScheduler;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.inventory.InventoryCloseEvent.Reason;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 看著別人的物品欄時，主人離開世界的處理。主人已經存檔，畫面沒關的話，觀看者還能再拿走一份。 */
class SharedInventoriesTest {

    private static Unsafe unsafe;

    private ServerPlayer holder;
    private ServerPlayer viewer;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    @BeforeEach
    void start() throws Exception {
        tiers(false);
        this.holder = (ServerPlayer)unsafe.allocateInstance(ServerPlayer.class);
        this.viewer = (ServerPlayer)unsafe.allocateInstance(ServerPlayer.class);
        this.viewer.containerMenu = menu(inventory(this.holder));
    }

    @AfterEach
    void stop() throws Exception {
        tiers(false);
    }

    /** 協調器為了原版指令啟用時，是否載入過標示支援的外掛。 */
    private static void tiers(final boolean loaded) throws Exception {
        tier("loaded", loaded);
        tier("active", loaded);
        tier("commandsOnly", loaded);
    }

    private static void tier(final String name, final boolean value) throws Exception {
        final var field = PluginTiers.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setBoolean(null, value);
    }

    private static void set(final Class<?> type, final String name, final Object target, final Object value) throws Exception {
        unsafe.putObject(target, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }

    private static Inventory inventory(final Player player) throws Exception {
        final Inventory inventory = (Inventory)unsafe.allocateInstance(Inventory.class);
        unsafe.putObject(inventory, unsafe.objectFieldOffset(Inventory.class.getField("player")), player);
        return inventory;
    }

    private static AbstractContainerMenu menu(final Inventory inventory) {
        return new AbstractContainerMenu(null, 1) {
            {
                this.slots.add(new Slot(inventory, 0, 0, 0));
            }

            @Override
            public ItemStack quickMoveStack(final Player player, final int slot) {
                return ItemStack.EMPTY;
            }

            @Override
            public boolean stillValid(final Player player) {
                return true;
            }

            @Override
            public org.bukkit.inventory.InventoryView getBukkitView() {
                return null;
            }
        };
    }

    private static CraftPlayer bukkit(final ServerPlayer player) throws Exception {
        final CraftPlayer bukkit = (CraftPlayer)unsafe.allocateInstance(CraftPlayer.class);
        for (final Class<?> type : new Class<?>[] {CraftEntity.class}) {
            unsafe.putObject(bukkit, unsafe.objectFieldOffset(type.getDeclaredField("entity")), player);
        }
        return bukkit;
    }

    /** 標示支援的外掛不必借用區域就能替玩家打開別人的背包，所以不能先判斷有沒有外掛碰過別的區域。 */
    @Test
    void 觀看者在別的區域時由他自己的區域關閉() throws Exception {
        assertTrue(SharedInventories.detach(this.holder, bukkit(this.viewer), Reason.UNLOADED));
        assertEquals(Reason.UNLOADED, this.viewer.containerMenu.lightcone$detached);
    }

    @Test
    void 已經要關閉時保留第一個原因() throws Exception {
        assertTrue(SharedInventories.detach(this.holder, bukkit(this.viewer), Reason.CANT_USE));
        assertTrue(SharedInventories.detach(this.holder, bukkit(this.viewer), Reason.UNLOADED));
        assertEquals(Reason.CANT_USE, this.viewer.containerMenu.lightcone$detached);
    }

    @Test
    void 看的是別人的背包時不受影響() throws Exception {
        this.viewer.containerMenu = menu(inventory((ServerPlayer)unsafe.allocateInstance(ServerPlayer.class)));
        assertTrue(SharedInventories.detach(this.holder, bukkit(this.viewer), Reason.UNLOADED));
        assertNull(this.viewer.containerMenu.lightcone$detached);
    }

    @Test
    void 主人自己的畫面不在這裡處理() throws Exception {
        this.holder.containerMenu = menu(inventory(this.holder));
        assertFalse(SharedInventories.detach(this.holder, bukkit(this.holder), Reason.UNLOADED));
        assertNull(this.holder.containerMenu.lightcone$detached);
    }

    @Test
    void 有任何外掛就可能碰到別的區域的物品欄() throws Exception {
        tier("active", true);
        tier("commandsOnly", true);
        assertFalse(PluginTiers.mayReachOthers());
        final PluginDescriptionFile meta = new PluginDescriptionFile(new java.io.StringReader("name: Native\nversion: 1\nmain: a.B\nfolia-supported: true\n"));
        assertTrue(PluginTiers.admit(meta));
        assertFalse(PluginTiers.isQueued(meta));
        assertTrue(PluginTiers.mayReachOthers());
        tier("active", false); // 沒有協調器就停不住別的區域，照 Folia 直接執行
        assertFalse(PluginTiers.mayReachOthers());
    }

    /** 加進觀看名單的工作要排到主人的區域，主人在那之前離線的話，沒有人知道這位玩家正在看。 */
    @Test
    void 打開時主人正好離開就替觀看者做記號() throws Exception {
        tiers(true);
        final CraftPlayer owner = bukkit(this.holder);
        final EntityScheduler scheduler = new EntityScheduler(owner);
        set(CraftEntity.class, "taskScheduler", owner, scheduler);
        set(Entity.class, "bukkitEntity", this.holder, owner);
        final AtomicInteger joined = new AtomicInteger();
        SharedInventories.atHolder(inventory(this.holder), this.viewer, joined::incrementAndGet);
        assertEquals(0, joined.get());
        assertNull(this.viewer.containerMenu.lightcone$detached);
        scheduler.retire();
        assertEquals(1, joined.get());
        assertEquals(Reason.UNLOADED, this.viewer.containerMenu.lightcone$detached);
    }

    @Test
    void 主人已經離開的畫面不能再操作() throws Exception {
        assertFalse(SharedInventories.isLeftOpen(this.viewer, this.viewer.containerMenu));
        set(Entity.class, "removalReason", this.holder, Entity.RemovalReason.CHANGED_DIMENSION);
        assertFalse(SharedInventories.isLeftOpen(this.viewer, this.viewer.containerMenu), "正在傳送，還會回來");
        set(Entity.class, "removalReason", this.holder, Entity.RemovalReason.UNLOADED_WITH_PLAYER);
        assertTrue(SharedInventories.isLeftOpen(this.viewer, this.viewer.containerMenu));
        assertFalse(SharedInventories.isLeftOpen(this.viewer, menu(inventory(this.viewer))), "自己的背包");
    }
}
