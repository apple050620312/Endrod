package io.github.apple050620312.lightcone.benchmark.load;

import java.util.List;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Observer;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;

/** 在已經載入的區塊上蓋一塊地：平整的地面、圍起來的動物、漏斗、紅石時脈與箱子。只在製作世界時使用。 */
final class Builder {

    private static final List<Class<? extends Animals>> ANIMALS = List.of(Cow.class, Sheep.class, Chicken.class);

    private final World world;

    Builder(final World world) {
        this.world = world;
    }

    int ground(final Plots.Spot center) {
        return Math.max(63, this.world.getHighestBlockYAt(center.x(), center.z(), HeightMap.MOTION_BLOCKING_NO_LEAVES));
    }

    void plot(final Plots.Spot center) {
        final int y = this.ground(center);
        this.level(center, 20, y);
        this.pen(center.plus(-18, -18), 12, y, 16);
        this.villagers(center.plus(-18, 4), y, 2);
        this.hoppers(center.plus(-2, -18), y, 8);
        this.clock(center.plus(-6, 14), y);
        this.block(center.plus(1, 1), y + 1).setType(Material.CHEST, false);
    }

    void town(final Plots.Spot center) {
        final int y = this.ground(center);
        this.level(center, 48, y);
        for (int i = 0; i < 4; i++) {
            this.pen(center.plus(-44 + i * 22, -46), 14, y, 20);
            this.clock(center.plus(-40 + i * 8, 34), y);
            this.hoppers(center.plus(-4 + i * 12, 32), y, 8);
        }
        this.villagers(center.plus(-44, 38), y, 5);
        this.villagers(center.plus(-32, 38), y, 5);
        this.block(center.plus(34, 0), y + 1).setType(Material.CHEST, false);
    }

    private Block block(final Plots.Spot spot, final int y) {
        return this.world.getBlockAt(spot.x(), y, spot.z());
    }

    private void level(final Plots.Spot center, final int half, final int y) {
        for (int dx = -half; dx < half; dx++) {
            for (int dz = -half; dz < half; dz++) {
                final Plots.Spot at = center.plus(dx, dz);
                for (int up = 24; up > 0; up--) {
                    final Block b = this.block(at, y + up);
                    if (!b.isEmpty()) {
                        b.setType(Material.AIR, false);
                    }
                }
                this.block(at, y).setType(Material.GRASS_BLOCK, false);
                this.block(at, y - 1).setType(Material.DIRT, false);
                this.block(at, y - 2).setType(Material.STONE, false);
            }
        }
    }

    private void fence(final Plots.Spot corner, final int size, final int y) {
        for (int i = 0; i < size; i++) {
            for (final Plots.Spot at : List.of(corner.plus(i, 0), corner.plus(i, size - 1), corner.plus(0, i),
                corner.plus(size - 1, i))) {
                // 用玻璃牆：不必計算相鄰的連接狀態，動物也跳不過去
                this.block(at, y + 1).setType(Material.GLASS, false);
                this.block(at, y + 2).setType(Material.GLASS, false);
            }
        }
    }

    private void pen(final Plots.Spot corner, final int size, final int y, final int count) {
        this.fence(corner, size, y);
        for (int i = 0; i < count; i++) {
            final Plots.Spot at = corner.plus(2 + i % 4 * 2, 2 + i / 4 * 2);
            this.spawn(at, y, ANIMALS.get(i % ANIMALS.size()));
        }
    }

    private void villagers(final Plots.Spot corner, final int y, final int count) {
        this.fence(corner, 8, y);
        for (int i = 0; i < count; i++) {
            this.block(corner.plus(1 + i, 1), y + 1).setType(Material.LECTERN, false);
            this.spawn(corner.plus(1 + i, 4), y, Villager.class);
        }
    }

    private void spawn(final Plots.Spot at, final int y, final Class<? extends LivingEntity> type) {
        this.world.spawn(new Location(this.world, at.x() + 0.5, y + 1, at.z() + 0.5), type, mob -> {
            mob.setPersistent(true);
            mob.setRemoveWhenFarAway(false);
        });
    }

    /** 兩個漏斗互相面對，物品一直來回。 */
    private void hoppers(final Plots.Spot corner, final int y, final int pairs) {
        for (int i = 0; i < pairs; i++) {
            final Block a = this.block(corner.plus(i % 4 * 3, i / 4 * 2), y + 1);
            final Block b = a.getRelative(BlockFace.EAST);
            this.hopper(a, BlockFace.EAST);
            this.hopper(b, BlockFace.WEST);
            ((org.bukkit.block.Hopper) a.getState(false)).getInventory().addItem(new ItemStack(Material.COBBLESTONE, 64));
        }
    }

    private void hopper(final Block block, final BlockFace facing) {
        block.setType(Material.HOPPER, false);
        final org.bukkit.block.data.type.Hopper data = (org.bukkit.block.data.type.Hopper) block.getBlockData();
        data.setFacing(facing);
        block.setBlockData(data, false);
    }

    /** 兩個偵測器互相觸發，旁邊接一格紅石粉與一盞燈。 */
    private void clock(final Plots.Spot corner, final int y) {
        final Block a = this.block(corner, y + 1);
        final Block b = a.getRelative(BlockFace.SOUTH);
        a.getRelative(BlockFace.NORTH).setType(Material.REDSTONE_WIRE, false);
        a.getRelative(BlockFace.NORTH, 2).setType(Material.REDSTONE_LAMP, false);
        this.observer(a, BlockFace.SOUTH, false);
        this.observer(b, BlockFace.NORTH, true);
        final Observer data = (Observer) a.getBlockData();
        data.setPowered(true);
        a.setBlockData(data, true);
    }

    private void observer(final Block block, final BlockFace facing, final boolean update) {
        block.setType(Material.OBSERVER, false);
        final Observer data = (Observer) block.getBlockData();
        data.setFacing(facing);
        block.setBlockData(data, update);
    }
}
