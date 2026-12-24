package lightcone.container;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.component.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.*;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.*;
import net.minecraft.world.item.enchantment.*;
/** 產生附魔、書本、自訂名稱與巢狀界伏盒等測試內容。 */
final class ItemSamples {
    static final Item[] BLOCKS = {Items.COBBLESTONE, Items.OAK_LOG, Items.IRON_INGOT, Items.REDSTONE, Items.WHEAT, Items.ARROW, Items.GUNPOWDER, Items.BONE, Items.GLASS, Items.STONE};
    static final Item[] GEAR = {Items.DIAMOND_SWORD, Items.NETHERITE_CHESTPLATE, Items.DIAMOND_PICKAXE, Items.BOW, Items.NETHERITE_BOOTS};
    final RegistryAccess reg; final List<Holder.Reference<Enchantment>> ench;
    ItemSamples(RegistryAccess reg) { this.reg = reg; this.ench = reg.lookupOrThrow(Registries.ENCHANTMENT).listElements().toList(); }
    ItemStack simple(Random r) { return new ItemStack(BLOCKS[r.nextInt(BLOCKS.length)], 1 + r.nextInt(64)); }
    ItemStack gear(Random r) {
        ItemStack s = new ItemStack(GEAR[r.nextInt(GEAR.length)]);
        s.set(DataComponents.CUSTOM_NAME, Component.literal("裝備 " + r.nextInt(100000)).withStyle(x -> x.withColor(r.nextInt(0xFFFFFF)).withItalic(false)));
        s.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("第一行 " + r.nextInt(1000)).withStyle(net.minecraft.ChatFormatting.GOLD), Component.literal("第二行").append(Component.literal(" 強化 +" + r.nextInt(20)).withStyle(net.minecraft.ChatFormatting.RED)))));
        for (int i = 0; i < 3; i++) s.enchant(ench.get(r.nextInt(ench.size())), 1 + r.nextInt(5));
        s.setDamageValue(r.nextInt(100)); CompoundTag t = new CompoundTag(), b = new CompoundTag(); b.putLong("lab:id", r.nextLong()); t.put("PublicBukkitValues", b); s.set(DataComponents.CUSTOM_DATA, CustomData.of(t));
        return s;
    }
    ItemStack book(Random r) {
        ItemStack s = new ItemStack(Items.WRITTEN_BOOK); List<Filterable<Component>> p = new ArrayList<>();
        for (int i = 0; i < 6; i++) p.add(Filterable.passThrough(Component.literal("第" + i + "頁 " + "內容".repeat(40) + r.nextInt()).withStyle(net.minecraft.ChatFormatting.DARK_BLUE)));
        s.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("書" + r.nextInt(1000)), "作者", 0, p, true)); return s;
    }
    ItemStack shulker(Random r, int kind) {
        List<ItemStack> l = new ArrayList<>(); for (int i = 0; i < 27; i++) l.add(kind == 0 ? simple(r) : kind == 1 ? gear(r) : r.nextInt(6) == 0 ? shulker(r, 0) : simple(r));
        ItemStack s = new ItemStack(Items.SHULKER_BOX); s.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(l)); s.set(DataComponents.CUSTOM_NAME, Component.literal("盒子" + r.nextInt(1000))); return s;
    }
    ItemStack make(Random r, boolean heavy) {
        int k = r.nextInt(100);
        if (!heavy) return k < 92 ? simple(r) : k < 98 ? gear(r) : shulker(r, 0);
        return k < 30 ? simple(r) : k < 65 ? gear(r) : k < 75 ? book(r) : k < 90 ? shulker(r, 0) : k < 97 ? shulker(r, 1) : shulker(r, 2);
    }
    NonNullList<ItemStack> fill(Random r, boolean heavy) { NonNullList<ItemStack> l = NonNullList.withSize(27, ItemStack.EMPTY); for (int i = 0; i < 27; i++) if (heavy || r.nextInt(100) < 65) l.set(i, make(r, heavy)); return l; }
}
