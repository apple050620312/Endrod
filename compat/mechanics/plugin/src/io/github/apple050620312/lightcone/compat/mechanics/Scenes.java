package io.github.apple050620312.lightcone.compat.mechanics;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.bukkit.GameEvent;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.Furnace;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Item;
import org.bukkit.entity.LeashHitch;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.Snowman;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Villager;
import org.bukkit.entity.boat.OakBoat;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.bukkit.util.Vector;

/**
 * 不涉及區域分合的情境。
 *
 * <p>每種機關蓋兩座：一座完全在單一區塊內，一座跨在區塊與區塊群組的角落（座標 6 的位置就是邊界）。
 */
final class Scenes {

    private Scenes() {}

    static List<Scene> all() {
        List<Scene> list = new ArrayList<>();
        exact(list, "repeater_clock", 200, Scenes::repeaterClock);
        exact(list, "comparator", 120, Scenes::comparator);
        exact(list, "observer_clock", 80, Scenes::observerClock);
        exact(list, "torch_burnout", 330, Scenes::torchBurnout);
        exact(list, "zero_tick", 70, Scenes::zeroTick);
        exact(list, "piston_push", 60, Scenes::pistonPush);
        exact(list, "slime_honey", 90, Scenes::slimeHoney);
        exact(list, "rails", 160, Scenes::rails);
        exact(list, "instant_chain", 60, Scenes::instantChain);
        exact(list, "piston_chain", 80, Scenes::pistonChain);
        exact(list, "note_target", 80, Scenes::noteTarget);
        exact(list, "sculk", 160, Scenes::sculk);
        exact(list, "sculk_calibrated", 160, Scenes::sculkCalibrated);
        exact(list, "hopper_chain", 440, Scenes::hopperChain);
        exact(list, "hopper_minecart", 300, Scenes::hopperMinecart);
        exact(list, "dropper_dispenser", 200, Scenes::dropperDispenser);
        exact(list, "crafter", 100, Scenes::crafter);
        exact(list, "sorter", 700, Scenes::sorter);
        exact(list, "furnace_brew", 460, Scenes::furnaceBrew);
        exact(list, "composter", 240, Scenes::composter);
        exact(list, "water_transport", 200, Scenes::waterTransport);
        exact(list, "water_spread", 180, Scenes::waterSpread);
        exact(list, "lava_spread", 460, Scenes::lavaSpread);
        exact(list, "lava_water", 260, Scenes::lavaWater);
        exact(list, "falling", 120, Scenes::falling);
        exact(list, "support", 100, Scenes::support);
        exact(list, "tnt_chain", 100, Scenes::tntChain);
        exact(list, "projectiles", 80, Scenes::projectiles);
        exact(list, "boat", 160, Scenes::boat);
        exact(list, "leash", 120, Scenes::leash);
        exact(list, "golem", 40, Scenes::golem);
        list.add(new Scene("villager_job", Kind.OUTCOME, 1200, true, Scenes::villagerJob));
        list.add(new Scene("breeding", Kind.OUTCOME, 700, true, Scenes::breeding));
        list.add(new Scene("portals", Kind.OUTCOME, 600, false, Scenes::portals));
        list.add(new Scene("pearl", Kind.OUTCOME, 200, true, Scenes::pearl));
        list.add(new Scene("crops", Kind.STAT, 1900, true, Scenes::crops));
        list.add(new Scene("spawner", Kind.STAT, 1600, true, Scenes::spawner));
        list.add(new Scene("drops", Kind.STAT, 40, false, Scenes::drops));
        list.add(new Scene("natural_spawn", Kind.STAT, 1600, true, Scenes::naturalSpawn));
        return list;
    }

    /** 只載入一個區塊，機關往外延伸到載入範圍的邊緣。 */
    static List<Scene> loadEdge() {
        return List.of(
            new Scene("edge_wire", Kind.LOAD_EDGE, 60, false, Scenes::edgeWire),
            new Scene("edge_projectile", Kind.LOAD_EDGE, 80, false, Scenes::edgeProjectile),
            new Scene("edge_tnt", Kind.LOAD_EDGE, 80, false, Scenes::edgeTnt));
    }

    private static void exact(List<Scene> list, String name, int ticks, Consumer<Stage> build) {
        list.add(new Scene(name, Kind.EXACT, ticks, false, build));
    }

    // ---------------------------------------------------------------- 紅石

    /** 四個不同延遲的中繼器圍成一圈，繞一圈 20 個 tick。 */
    static void repeaterRing(Stage s, int x, int z) {
        s.wire(x, 0, z, "es");
        s.wire(x + 2, 0, z, "sw");
        s.wire(x + 2, 0, z + 2, "nw");
        s.wire(x, 0, z + 2, "ne");
        s.set(x + 1, 0, z, "repeater[facing=west,delay=1]");
        s.set(x + 2, 0, z + 1, "repeater[facing=north,delay=2]");
        s.set(x + 1, 0, z + 2, "repeater[facing=east,delay=3]");
        s.set(x, 0, z + 1, "repeater[facing=south,delay=4]");
        s.pulse(x, 0, z - 1, 2, 6);
    }

    /** 從圈上的紅石線往東接出訊號。 */
    static void ringOutput(Stage s, int x, int z) {
        s.wire(x, 0, z, "esw");
        s.set(x + 1, 0, z, "repeater[facing=west,delay=1]");
    }

    private static void repeaterClock(Stage s) {
        repeaterRing(s, 5, 5);
        ringOutput(s, 7, 5);
        s.set(9, 0, 5, "redstone_lamp");
        s.watchBox("b", 5, 0, 4, 9, 0, 7);
        s.expect("b[6,0,5]", 15);
        s.expect("b[9,0,5]", 15);
    }

    private static void comparator(Stage s) {
        s.set(5, 0, 3, "chest");
        s.set(6, 0, 3, "comparator[facing=west]");
        for (int x = 7; x <= 13; x++) {
            s.wire(x, 0, 3, "ew");
        }
        // 隔著一個方塊讀取
        s.set(4, 0, 6, "barrel");
        s.set(5, 0, 6, "stone");
        s.set(6, 0, 6, "comparator[facing=west]");
        s.wire(7, 0, 6, "ew");
        for (int i = 0; i < 10; i++) {
            int slot = i;
            s.at(2 + i * 6, () -> s.item(5, 0, 3, slot, Material.COBBLESTONE, 64));
            s.at(4 + i * 6, () -> s.item(4, 0, 6, slot, Material.COBBLESTONE, 64));
        }
        s.at(80, () -> s.inventory(5, 0, 3).clear());
        // 減法模式自己接回側面，持續振盪
        s.set(5, 0, 10, "comparator[facing=west,mode=subtract]");
        s.wire(6, 0, 10, "sw");
        s.wire(6, 0, 11, "nw");
        s.wire(5, 0, 11, "ew");
        s.at(3, () -> s.put(4, 0, 10, "redstone_block"));
        s.watchBox("b", 4, 0, 3, 13, 0, 11);
        s.expect("b[7,0,3]", 5);
        s.expect("b[7,0,6]", 5);
        s.expect("b[6,0,10]", 20);
    }

    private static void observerClock(Stage s) {
        s.set(5, 0, 5, "observer[facing=east]");
        s.wire(4, 0, 5, "ew");
        s.set(7, 0, 5, "redstone_lamp");
        s.at(3, () -> s.put(6, 0, 5, "observer[facing=west]"));
        for (int x = 1; x <= 12; x++) {
            s.set(x, 0, 9, "observer[facing=west]");
        }
        s.set(13, 0, 9, "redstone_lamp");
        s.at(5, () -> s.put(0, 0, 9, "stone"));
        s.at(40, () -> s.put(0, 0, 9, "air"));
        s.watchBox("b", 0, 0, 5, 13, 0, 9);
        s.expect("b[5,0,5]", 20);
        s.expect("b[13,0,9]", 4);
    }

    static void torch(Stage s, int x, int z) {
        s.set(x, 0, z, "repeater[facing=west,delay=1]");
        s.set(x + 1, 0, z, "stone");
        s.set(x + 1, 1, z, "redstone_torch");
        s.set(x + 1, 2, z, "redstone_lamp[lit=true]");
    }

    private static void torchBurnout(Stage s) {
        torch(s, 5, 5);
        for (int i = 0; i < 12; i++) {
            s.pulse(4, 0, 5, 4 + i * 6, 7 + i * 6);
        }
        s.watchBox("b", 4, 0, 5, 6, 2, 5);
        s.expect("b[6,1,5]", 12);
    }

    private static void zeroTick(Stage s) {
        s.set(5, 0, 3, "sticky_piston[facing=east]");
        s.set(6, 0, 3, "stone");
        s.set(5, 0, 7, "piston[facing=east]");
        s.set(6, 0, 7, "stone");
        s.set(5, 0, 11, "repeater[facing=west,delay=1]");
        s.wire(6, 0, 11, "ew");
        s.set(7, 0, 11, "repeater[facing=west,delay=3]");
        s.set(8, 0, 11, "redstone_lamp");
        for (int z = 3; z <= 11; z += 4) {
            // 長度 0 的脈衝：同一個 tick 內放上又拿掉
            for (int length = 0; length <= 4; length++) {
                s.pulse(4, 0, z, 5 + length * 12, 5 + length * 13);
            }
        }
        s.watchBox("b", 4, 0, 3, 8, 0, 11);
        s.expect("b[5,0,3]", 4);
        s.expect("b[5,0,7]", 4);
        s.expect("b[8,0,11]", 4);
    }

    private static void pistonPush(Stage s) {
        s.set(0, 0, 3, "piston[facing=east]");
        s.fill(1, 0, 3, 12, 0, 3, "stone");
        // 13 個方塊超過上限，不可以推動
        s.set(0, 0, 6, "piston[facing=east]");
        s.fill(1, 0, 6, 13, 0, 6, "stone");
        s.set(5, 0, 10, "sticky_piston[facing=east]");
        s.set(6, 0, 10, "slime_block");
        s.set(6, 1, 10, "stone");
        s.set(6, 0, 11, "honey_block");
        s.set(6, 0, 12, "stone");
        for (int z : new int[] {3, 6}) {
            s.pulse(-1, 0, z, 5, 20);
        }
        s.pulse(4, 0, 10, 5, 20);
        s.pulse(4, 0, 10, 30, 32);
        s.watchBox("b", -1, 0, 3, 14, 1, 12);
        s.expect("b[13,0,3]", 1);
        s.expect("b[7,1,10]", 2);
        s.sample(() -> {
            if (!s.block(14, 0, 6).isEmpty()) {
                s.fail("推動了 13 個方塊");
            }
        });
    }

    private static void slimeHoney(Stage s) {
        s.set(5, 0, 4, "sticky_piston[facing=up]");
        s.set(5, 1, 4, "slime_block");
        s.drop(5.5, 2.01, 4.5, Material.GOLD_INGOT, 3);
        s.set(9, 0, 4, "sticky_piston[facing=up]");
        s.set(9, 1, 4, "slime_block");
        s.spawn(RideableMinecart.class, 9.5, 2.01, 4.5, _ -> {});
        s.set(4, 0, 9, "sticky_piston[facing=east]");
        s.set(5, 0, 9, "honey_block");
        s.spawn(RideableMinecart.class, 5.5, 0.95, 9.5, _ -> {});
        for (int[] p : new int[][] {{4, 4}, {8, 4}, {3, 9}}) {
            s.pulse(p[0], 0, p[1], 20, 30);
            s.pulse(p[0], 0, p[1], 60, 70);
        }
        s.watchBox("b", 4, 0, 4, 9, 2, 9);
        s.watchEntities("e", 20, _ -> true);
        s.expect("e.item#1", 15);
        s.expect("e.minecart#1", 15);
        s.expect("e.minecart#2", 5);
    }

    private static void rails(Stage s) {
        // 一個動力源只能傳 9 節
        s.fill(0, 0, 2, 13, 0, 2, "powered_rail[shape=east_west]");
        s.pulse(-1, 0, 2, 5, 20);
        s.fill(0, 0, 7, 12, 0, 7, "rail[shape=east_west]");
        for (int x : new int[] {0, 1, 11, 12}) {
            s.set(x, -1, 7, "redstone_block");
            s.set(x, 0, 7, "powered_rail[shape=east_west,powered=true]");
        }
        s.set(7, 0, 7, "detector_rail[shape=east_west]");
        s.set(7, 0, 8, "redstone_lamp");
        s.set(-1, 0, 7, "stone");
        s.set(13, 0, 7, "stone");
        s.spawn(RideableMinecart.class, 1.5, 0.0625, 7.5, cart -> cart.setVelocity(new Vector(0.3, 0, 0)));
        s.watchBox("b", 0, 0, 2, 13, 0, 8);
        s.watchEntities("e", 20, _ -> true);
        s.expect("b[8,0,2]", 2);
        s.expect("b[7,0,8]", 4);
        s.expect("e.minecart#1", 100);
    }

    private static void instantChain(Stage s) {
        for (int x = 0; x <= 13; x++) {
            s.wire(x, 0, 2, "ew");
        }
        s.set(5, 24, 6, "stone");
        s.fill(6, 1, 6, 6, 24, 6, "vine[west=true]");
        s.pulse(-1, 0, 2, 5, 15);
        s.at(20, () -> s.put(5, 24, 6, "air"));
        s.watchBox("w", 0, 0, 2, 13, 0, 2);
        s.watchBox("v", 6, 1, 6, 6, 24, 6);
        s.expect("w", 28);
        s.expect("v", 24);
    }

    /** 每個活塞被前一個活塞推出的紅石磚啟動。收回時整串在同一個 tick 內完成。 */
    private static void pistonChain(Stage s) {
        for (int i = 0; i < 6; i++) {
            s.set(3 + i, 0, 2 * i, "sticky_piston[facing=south]");
            s.set(3 + i, 0, 2 * i + 1, "redstone_block");
        }
        s.pulse(3, 0, -1, 5, 40);
        s.watchBox("b", 3, 0, 0, 8, 0, 13);
        s.expect("b[8,0,10]", 2);
    }

    private static void noteTarget(Stage s) {
        s.set(5, 0, 5, "note_block[note=3]");
        s.pulse(4, 0, 5, 5, 10);
        s.pulse(4, 0, 5, 20, 21);
        s.set(8, 0, 9, "target");
        s.wire(7, 0, 9, "ew");
        s.at(30, () -> s.spawn(Arrow.class, 8.5, 5.5, 9.5, arrow -> arrow.setVelocity(new Vector(0, -1, 0))));
        s.watchBox("b", 4, 0, 5, 8, 0, 9);
        s.watchEntities("e", 20, _ -> true);
        s.expect("note", 2);
        s.expect("b[8,0,9]", 2);
        s.expect("b[7,0,9]", 2);
    }

    private static void event(Stage s, int tick, double x, double y, double z) {
        s.at(tick, () -> s.world.sendGameEvent(null, GameEvent.BLOCK_PLACE, s.at(x, y, z).toVector()));
    }

    private static void sculk(Stage s) {
        s.set(5, 0, 5, "sculk_sensor");
        s.wire(4, 0, 5, "ew");
        event(s, 5, 12.5, 0.5, 5.5);
        // 感測半徑 8 格，邊界內外各一次
        event(s, 60, 13.5, 0.5, 5.5);
        event(s, 110, 14.5, 0.5, 5.5);
        s.watchBox("b", 4, 0, 5, 5, 0, 5);
        s.expect("b[5,0,5]", 5);
    }

    private static void sculkCalibrated(Stage s) {
        s.set(3, 0, 5, "calibrated_sculk_sensor[facing=east]");
        event(s, 5, 10.5, 0.5, 5.5);
        event(s, 60, 19.5, 0.5, 5.5);
        event(s, 110, 20.5, 0.5, 5.5);
        s.watchBox("b", 3, 0, 5, 3, 0, 5);
        s.expect("b[3,0,5]", 5);
    }

    // ---------------------------------------------------------------- 物品

    private static void hopperChain(Stage s) {
        s.set(0, 1, 6, "chest");
        s.set(12, 0, 6, "chest");
        s.watchInventory("c.in", 0, 1, 6);
        for (int x = 0; x <= 11; x++) {
            s.set(x, 0, 6, "hopper[facing=east]");
            s.watchInventory("h" + x, x, 0, 6);
        }
        s.watchInventory("c.out", 12, 0, 6);
        s.item(0, 1, 6, 0, Material.COBBLESTONE, 30);
        s.item(0, 1, 6, 5, Material.DIAMOND, 5);
        // 中途用紅石鎖住一節再放開
        s.pulse(6, 0, 7, 120, 151);
        s.conserve("total", s::totalItems);
        s.expect("c.out", 30);
    }

    private static void hopperMinecart(Stage s) {
        s.set(5, 1, 5, "chest");
        s.set(5, -1, 5, "hopper[facing=east]");
        s.set(6, -1, 5, "chest");
        s.set(5, 0, 5, "rail[shape=east_west]");
        s.item(5, 1, 5, 0, Material.IRON_INGOT, 20);
        s.item(5, 1, 5, 9, Material.GOLD_INGOT, 6);
        HopperMinecart cart = s.spawn(HopperMinecart.class, 5.5, 0.0625, 5.5, _ -> {});
        s.watchInventory("top", 5, 1, 5);
        s.watchInventory("cart", cart.getInventory());
        s.watchInventory("hopper", 5, -1, 5);
        s.watchInventory("bottom", 6, -1, 5);
        s.conserve("total", s::totalItems);
        s.expect("bottom", 20);
    }

    private static void dropperDispenser(Stage s) {
        s.set(3, 0, 3, "dropper[facing=east]");
        s.set(4, 0, 3, "chest");
        s.item(3, 0, 3, 0, Material.STONE, 10);
        s.set(5, 0, 9, "dispenser[facing=east]");
        s.item(5, 0, 9, 0, Material.WATER_BUCKET, 1);
        for (int i = 0; i < 8; i++) {
            s.pulse(2, 0, 3, 5 + i * 10, 7 + i * 10);
        }
        s.pulse(4, 0, 9, 10, 14);
        s.pulse(4, 0, 9, 90, 94);
        s.watchInventory("dropper", 3, 0, 3);
        s.watchInventory("chest", 4, 0, 3);
        s.watchInventory("dispenser", 5, 0, 9);
        s.watchBox("b", 0, 0, 3, 13, 0, 13);
        s.conserve("total", s::totalItems);
        s.expect("chest", 8);
        s.expect("dispenser", 2);
        s.expect("b[8,0,9]", 2);
    }

    private static void crafter(Stage s) {
        s.set(5, 1, 5, "crafter[orientation=down_south]");
        s.set(5, 0, 5, "chest");
        s.item(5, 1, 5, 4, Material.OAK_LOG, 5);
        for (int i = 0; i < 6; i++) {
            s.pulse(4, 1, 5, 5 + i * 12, 8 + i * 12);
        }
        s.watchInventory("crafter", 5, 1, 5);
        s.watchInventory("chest", 5, 0, 5);
        s.watchBox("b", 5, 1, 5, 5, 1, 5);
        s.expect("chest", 5);
    }

    /** 常見的物品分類機：比較器讀過濾漏斗，超過門檻才放開下方的漏斗。 */
    private static void sorter(Stage s) {
        s.set(5, 4, 6, "chest");
        s.set(5, 3, 6, "hopper[facing=east]");
        s.set(6, 3, 6, "chest");
        s.set(5, 2, 6, "hopper[facing=north]");
        s.set(5, 2, 5, "stone");
        s.set(5, 1, 6, "hopper[facing=down,enabled=false]");
        s.set(5, 0, 6, "chest");
        s.fill(5, 1, 7, 5, 1, 9, "stone");
        s.fill(6, 0, 7, 6, 0, 8, "stone");
        s.fill(6, 2, 7, 6, 2, 8, "stone");
        s.set(6, 1, 6, "stone");
        s.set(5, 2, 7, "comparator[facing=north]");
        s.wire(5, 2, 8, "ns");
        s.wire(5, 2, 9, "ns");
        s.wire(6, 1, 7, "ns");
        s.wire(6, 1, 8, "ns");
        s.item(5, 2, 6, 0, Material.DIAMOND, 18);
        Material[] fillers = {Material.STICK, Material.STRING, Material.FEATHER, Material.PAPER};
        for (int i = 0; i < 4; i++) {
            s.item(5, 2, 6, i + 1, fillers[i], 1);
        }
        s.put(6, 1, 9, "redstone_wall_torch[facing=east]");
        s.at(20, () -> {
            for (int i = 0; i < 6; i++) {
                s.item(5, 4, 6, i, i % 2 == 0 ? Material.DIAMOND : Material.COBBLESTONE, 8);
            }
        });
        s.watchInventory("source", 5, 4, 6);
        s.watchInventory("top", 5, 3, 6);
        s.watchInventory("filter", 5, 2, 6);
        s.watchInventory("lower", 5, 1, 6);
        s.watchInventory("sorted", 5, 0, 6);
        s.watchInventory("overflow", 6, 3, 6);
        s.watchBox("b", 5, 1, 6, 6, 2, 9);
        int[] seen = {0};
        s.sample(() -> {
            // 第 20 個 tick 才放入物品，所以之後才檢查總數
            int now = s.totalItems();
            if (s.t > 20 && now != seen[0] && s.t > 21) {
                s.fail("總數從 " + seen[0] + " 變成 " + now);
            }
            seen[0] = now;
            if (s.inventory(5, 0, 6).contains(Material.COBBLESTONE)) {
                s.fail("分類錯誤");
            }
        });
        s.expect("sorted", 10);
        s.expect("overflow", 20);
        s.expect("b[6,1,9]", 4);
    }

    static Object furnaceText(Stage s, int x, int y, int z) {
        Furnace f = (Furnace) s.block(x, y, z).getState(false);
        return "burn=" + f.getBurnTime() + ";cook=" + f.getCookTime() + ';' + Stage.text(f.getInventory());
    }

    static void fillFurnace(Stage s, int x, int y, int z, Material input, int amount, Material fuel, int fuelAmount) {
        s.item(x, y, z, 0, input, amount);
        s.item(x, y, z, 1, fuel, fuelAmount);
    }

    static void fillBrewing(Stage s, int x, int y, int z) {
        for (int i = 0; i < 3; i++) {
            ItemStack bottle = new ItemStack(Material.POTION);
            PotionMeta meta = (PotionMeta) bottle.getItemMeta();
            meta.setBasePotionType(PotionType.WATER);
            bottle.setItemMeta(meta);
            s.inventory(x, y, z).setItem(i, bottle);
        }
        s.item(x, y, z, 3, Material.NETHER_WART, 1);
        s.item(x, y, z, 4, Material.BLAZE_POWDER, 1);
    }

    static Object brewingText(Stage s, int x, int y, int z) {
        BrewingStand b = (BrewingStand) s.block(x, y, z).getState(false);
        return "brew=" + b.getBrewingTime() + ";fuel=" + b.getFuelLevel() + ';' + Stage.text(b.getInventory());
    }

    private static void furnaceBrew(Stage s) {
        s.set(3, 0, 3, "blast_furnace");
        s.set(5, 0, 3, "smoker");
        s.set(7, 0, 3, "furnace");
        s.set(7, -1, 3, "hopper[facing=down]");
        s.set(5, 0, 8, "brewing_stand");
        s.at(2, () -> {
            fillFurnace(s, 3, 0, 3, Material.RAW_IRON, 3, Material.COAL, 1);
            fillFurnace(s, 5, 0, 3, Material.BEEF, 4, Material.STICK, 3);
            fillFurnace(s, 7, 0, 3, Material.COBBLESTONE, 4, Material.COAL, 1);
            fillBrewing(s, 5, 0, 8);
        });
        s.watch("blast", () -> furnaceText(s, 3, 0, 3));
        s.watch("smoker", () -> furnaceText(s, 5, 0, 3));
        s.watch("furnace", () -> furnaceText(s, 7, 0, 3));
        s.watchInventory("hopper", 7, -1, 3);
        s.watch("brewing", () -> brewingText(s, 5, 0, 8));
        s.watchBox("b", 3, 0, 3, 7, 0, 3);
        s.expect("blast", 300);
        s.expect("smoker", 150);
        s.expect("hopper", 2);
        s.expect("brewing", 400);
    }

    private static void composter(Stage s) {
        s.set(5, 1, 5, "hopper[facing=down]");
        s.set(5, 0, 5, "composter");
        s.set(5, -1, 5, "hopper[facing=down]");
        s.set(5, -2, 5, "chest");
        // 南瓜派一定會增加一層，沒有亂數
        s.item(5, 1, 5, 0, Material.PUMPKIN_PIE, 20);
        s.watchInventory("in", 5, 1, 5);
        s.watchInventory("hopper", 5, -1, 5);
        s.watchInventory("out", 5, -2, 5);
        s.watchBox("b", 5, 0, 5, 5, 0, 5);
        s.expect("b[5,0,5]", 15);
        s.expect("out", 2);
    }

    private static void waterTransport(Stage s) {
        s.fill(-1, 0, 4, 9, 0, 6, "stone");
        s.fill(0, 0, 5, 8, 0, 5, "air");
        s.set(8, -1, 5, "hopper[facing=down]");
        s.set(8, -2, 5, "chest");
        s.put(0, 0, 5, "water");
        s.watchInventory("hopper", 8, -1, 5);
        s.watchInventory("chest", 8, -2, 5);
        s.at(60, () -> {
            s.drop(1.5, 0.6, 5.5, Material.DIAMOND, 7);
            s.drop(2.5, 0.6, 5.4, Material.EMERALD, 3);
            s.drop(4.5, 0.6, 5.6, Material.GOLD_INGOT, 11);
        });
        s.sample(() -> {
            if (s.t > 60 && s.totalItems() != 21) {
                s.fail("物品總數是 " + s.totalItems());
            }
        });
        s.watchBox("b", 0, 0, 5, 8, 0, 5);
        s.watchEntities("e", 20, _ -> true);
        s.expect("b", 7);
        s.expect("chest", 5);
        s.expect("e.item", 60);
    }

    // ---------------------------------------------------------------- 流體與重力

    private static void waterSpread(Stage s) {
        s.set(6, 0, 6, "stone");
        s.set(9, 0, 6, "stone");
        s.at(2, () -> s.put(6, 1, 6, "water"));
        s.at(80, () -> s.put(6, 1, 6, "air"));
        s.watchBox("b", -2, 0, -2, 14, 1, 14);
        s.expect("b", 200);
    }

    private static void lavaSpread(Stage s) {
        s.at(2, () -> s.put(6, 0, 6, "lava"));
        s.at(200, () -> s.put(6, 0, 6, "air"));
        s.watchBox("b", 1, 0, 1, 11, 0, 11);
        s.expect("b", 40);
    }

    private static void lavaWater(Stage s) {
        for (int z : new int[] {2, 6}) {
            s.fill(0, 0, z - 1, 12, 0, z + 1, "stone");
            s.fill(1, 0, z, 11, 0, z, "air");
        }
        // 水先到：碰到岩漿源變成黑曜石；岩漿先流：流動的岩漿變成鵝卵石
        s.at(2, () -> s.put(9, 0, 2, "lava"));
        s.at(4, () -> s.put(4, 0, 2, "water"));
        s.at(2, () -> s.put(9, 0, 6, "lava"));
        s.at(100, () -> s.put(2, 0, 6, "water"));
        // 岩漿往下流進水裡變成石頭
        s.fill(4, 0, 10, 8, 0, 12, "stone");
        s.set(6, 0, 11, "water");
        s.at(5, () -> s.put(6, 3, 11, "lava"));
        s.watchBox("b", 0, 0, 1, 12, 3, 12);
        s.expect("b[9,0,2]", 2);
        s.expect("b", 20);
        s.at(259, () -> {
            for (Material made : new Material[] {Material.OBSIDIAN, Material.COBBLESTONE}) {
                boolean found = false;
                for (int x = 1; x <= 11; x++) {
                    found |= s.block(x, 0, 2).getType() == made || s.block(x, 0, 6).getType() == made;
                }
                if (!found) {
                    s.fail("沒有產生 " + made);
                }
            }
            if (s.block(6, 0, 11).getType() != Material.STONE && s.block(6, 1, 11).getType() != Material.STONE) {
                s.fail("沒有產生石頭");
            }
        });
    }

    private static void falling(Stage s) {
        for (int y = 0; y < 5; y++) {
            int height = 6 + y;
            s.at(2, () -> s.put(3, height, 3, "sand"));
        }
        s.set(5, 9, 5, "gravel");
        s.set(5, 8, 5, "stone");
        s.at(10, () -> s.put(5, 8, 5, "air"));
        s.fill(6, 0, 8, 8, 0, 10, "stone");
        s.set(7, 0, 9, "water");
        s.at(5, () -> s.put(7, 8, 9, "white_concrete_powder"));
        s.watchBox("b", 3, 0, 3, 8, 10, 9);
        s.watchEntities("e", 20, _ -> true);
        s.expect("e.falling_block", 60);
        s.expect("b[3,4,3]", 1);
        s.expect("b[7,0,9]", 1);
    }

    /** 鷹架、樹葉與雪層：支撐消失後的連鎖反應。 */
    private static void support(Stage s) {
        s.put(2, 0, 2, "scaffolding[distance=0,bottom=false]");
        s.put(2, 1, 2, "scaffolding[distance=0,bottom=false]");
        s.put(2, 2, 2, "scaffolding[distance=0,bottom=false]");
        for (int i = 1; i <= 7; i++) {
            int x = 2 + i;
            s.at(2 + i * 2, () -> s.put(x, 2, 2, "scaffolding[distance=7,bottom=true]"));
        }
        s.at(40, () -> s.put(2, 0, 2, "air"));
        s.set(0, 0, 11, "oak_log");
        for (int x = 1; x <= 8; x++) {
            s.set(x, 0, 11, "oak_leaves[distance=" + Math.min(7, x) + ",persistent=true]");
        }
        s.at(20, () -> s.put(0, 0, 11, "air"));
        s.set(6, 0, 7, "stone");
        s.set(6, 1, 7, "snow[layers=3]");
        s.at(10, () -> s.put(6, 0, 7, "air"));
        s.watchBox("b", 0, 0, 2, 9, 2, 11);
        s.expect("b[4,2,2]", 2);
        s.expect("b[3,0,11]", 1);
        s.expect("b[6,1,7]", 1);
    }

    // ---------------------------------------------------------------- 實體

    private static TNTPrimed tnt(Stage s, double x, double y, double z, int fuse) {
        return s.spawn(TNTPrimed.class, x, y, z, tnt -> tnt.setFuseTicks(fuse));
    }

    private static void tntChain(Stage s) {
        s.at(2, () -> {
            tnt(s, 5.5, 0, 5.5, 20);
            tnt(s, 6.7, 0, 5.8, 30);
            // 同一個 tick 內依序爆炸，前一個會推動後一個
            tnt(s, 7.5, 0, 6.6, 40);
            tnt(s, 7.1, 0, 7.4, 40);
            tnt(s, 5.9, 0, 7.9, 40);
            tnt(s, 4.3, 0, 7.2, 70);
        });
        s.watchEntities("e", 24, _ -> true);
        s.expect("e.tnt#6", 60);
    }

    private static void projectiles(Stage s) {
        s.fill(20, 0, 0, 20, 8, 12, "stone");
        double[] speeds = {0.6, 1.5, 3, 8};
        for (int i = 0; i < speeds.length; i++) {
            double speed = speeds[i];
            double z = 1.5 + i * 3;
            s.at(2, () -> s.spawn(Arrow.class, 1.5, 1.5, z, a -> a.setVelocity(new Vector(speed, 0.2, 0))));
            s.at(40, () -> s.spawn(Snowball.class, 1.5, 1.5, z, a -> a.setVelocity(new Vector(speed, 0.2, 0))));
        }
        s.watchEntities("e", 24, _ -> true);
        s.expect("e.arrow#1", 8);
        s.expect("e.arrow#4", 2);
        s.expect("e.snowball#2", 5);
    }

    private static void boat(Stage s) {
        s.fill(0, -1, 4, 18, -1, 6, "packed_ice");
        s.set(19, 0, 5, "stone");
        s.spawn(OakBoat.class, 1.5, 0, 5.5, boat -> boat.setVelocity(new Vector(0.7, 0, 0.02)));
        s.fill(4, -2, 9, 8, -1, 13, "water");
        s.spawn(OakBoat.class, 6.5, 3, 11.5, boat -> boat.setVelocity(new Vector(0.05, 0, 0)));
        s.watchEntities("e", 24, _ -> true);
        s.expect("e.oak_boat#1", 40);
        s.expect("e.oak_boat#2", 40);
    }

    private static void leash(Stage s) {
        for (int i = 0; i < 2; i++) {
            int z = 2 + i * 8;
            // 第二艘推得夠遠，拴繩會斷
            double speed = i == 0 ? 0.6 : 13;
            s.fill(0, -1, z - 1, 22, -1, z + 1, "packed_ice");
            s.set(1, 0, z, "oak_fence");
            LeashHitch hitch = s.world.spawn(s.at(1.5, 0.5, z + 0.5), LeashHitch.class);
            OakBoat boat = s.spawn(OakBoat.class, 3.5, 0, z + 0.5, _ -> {});
            s.at(2, () -> {
                if (!boat.setLeashHolder(hitch)) {
                    s.fail("無法拴上");
                }
                boat.setVelocity(new Vector(speed, 0, 0));
            });
            s.watch("leashed" + i, boat::isLeashed);
        }
        s.watchEntities("e", 24, e -> e instanceof OakBoat);
        s.expect("e.oak_boat#1", 40);
        s.expect("leashed0", 1);
        s.expect("leashed1", 2);
    }

    private static void golem(Stage s) {
        s.fill(4, 1, 4, 6, 1, 4, "iron_block");
        s.set(5, 0, 4, "iron_block");
        s.at(5, () -> s.put(5, 2, 4, "carved_pumpkin"));
        s.fill(6, 0, 9, 6, 1, 9, "snow_block");
        s.at(5, () -> s.put(6, 2, 9, "carved_pumpkin"));
        s.watchBox("b", 4, 0, 4, 6, 2, 9);
        s.watch("golems", () -> count(s, IronGolem.class) + "," + count(s, Snowman.class));
        s.expect("golems", 1);
        s.at(39, () -> {
            if (count(s, IronGolem.class) != 1 || count(s, Snowman.class) != 1) {
                s.fail("魔像數量不對");
            }
        });
    }

    private static int count(Stage s, Class<? extends Entity> type) {
        return s.world.getNearbyEntities(s.at(6, 0, 6), 24, 24, 24, type::isInstance).size();
    }

    private static void pen(Stage s, int x1, int z1, int x2, int z2) {
        for (int y = 0; y <= 1; y++) {
            s.fill(x1, y, z1, x2, y, z2, "glass");
            s.fill(x1 + 1, y, z1 + 1, x2 - 1, y, z2 - 1, "air");
        }
    }

    private static void villagerJob(Stage s) {
        pen(s, 1, 1, 11, 11);
        s.put(9, 0, 9, "composter");
        s.at(2, () -> {
            Villager villager = s.spawn(Villager.class, 3.5, 0, 3.5, v -> {
                v.setAdult();
                v.setProfession(Villager.Profession.NONE);
            });
            String[] seen = {"none"};
            s.sample(() -> {
                String now = villager.getProfession().getKey().getKey();
                if (!now.equals(seen[0])) {
                    s.notes.add("第 " + s.t + " 個 tick 變成 " + now);
                    seen[0] = now;
                }
            });
            s.at(1199, () -> s.result("profession", seen[0]));
        });
    }

    private static void breeding(Stage s) {
        pen(s, 3, 3, 9, 9);
        s.at(2, () -> {
            for (int i = 0; i < 2; i++) {
                s.spawn(Cow.class, 5 + i * 2, 0, 6.5, cow -> {
                    cow.setAdult();
                    cow.setLoveModeTicks(600);
                });
            }
        });
        s.at(699, () -> {
            var cows = s.world.getNearbyEntities(s.at(6, 0, 6), 12, 6, 12, e -> e instanceof Cow);
            s.result("adults", cows.stream().filter(c -> ((Ageable) c).isAdult()).count());
            s.result("babies", cows.stream().filter(c -> !((Ageable) c).isAdult()).count());
        });
    }

    private static void portals(Stage s) {
        s.fill(4, 0, 5, 7, 4, 5, "obsidian");
        s.fill(5, 1, 5, 6, 3, 5, "nether_portal[axis=x]");
        s.set(10, 0, 10, "end_portal");
        Material[] kinds = {Material.DIAMOND, Material.EMERALD, Material.GOLD_INGOT, Material.IRON_INGOT};
        for (int i = 0; i < kinds.length; i++) {
            Material kind = kinds[i];
            s.at(5 + i * 20, () -> {
                s.plugin.track(s.drop(5.6, 1.1, 5.5, kind, 3), s, "nether");
                s.plugin.track(s.drop(10.5, 1.5, 10.5, kind, 4), s, "end");
            });
        }
        s.at(599, () -> {
            for (Entity left : s.world.getNearbyEntities(s.at(6, 0, 6), 24, 24, 24, Item.class::isInstance)) {
                s.notes.add("留下的物品：" + Stage.text(((Item) left).getItemStack()) + "，存在 " + left.getTicksLived() + " 個 tick，傳送冷卻 "
                    + left.getPortalCooldown() + (s.plugin.hasArrived(left) ? "，曾經抵達另一個世界" : "，從未抵達另一個世界"));
            }
            // 只算自己丟的：新開的傳送門會壓到地獄的植物，那些掉落物可能穿過門來到這裡
            s.result("left_behind", s.world.getNearbyEntities(s.at(6, 0, 6), 24, 24, 24,
                e -> e instanceof Item item && java.util.Arrays.asList(kinds).contains(item.getItemStack().getType())).size());
            s.result("arrived", s.plugin.arrivals(s));
        });
    }

    private static void pearl(Stage s) {
        s.fill(16, 0, 3, 16, 6, 8, "stone");
        s.at(20, () -> {
            Projectile pearl = s.player.launchProjectile(EnderPearl.class, new Vector(1.1, 0.35, 0));
            pearl.setVelocity(new Vector(1.1, 0.35, 0));
        });
        s.at(199, () -> {
            Location l = s.player.getLocation();
            s.result("pearls", count(s, EnderPearl.class));
            s.result("moved", s.player.getWorld() == s.world && l.getX() - s.ox > 14);
            s.result("player", String.format(java.util.Locale.ROOT, "%.3f,%.3f,%.3f", l.getX() - s.ox, l.getY() - Stage.FLOOR, l.getZ() - s.oz));
        });
    }

    // ---------------------------------------------------------------- 有亂數的

    private static void crops(Stage s) {
        s.fill(0, -1, 0, 12, -1, 12, "farmland[moisture=7]");
        s.fill(0, 0, 0, 12, 0, 12, "wheat[age=0]");
        for (int x : new int[] {2, 6, 10}) {
            for (int z : new int[] {2, 6, 10}) {
                s.set(x, -1, z, "water");
                s.set(x, 0, z, "lily_pad");
            }
        }
        for (int tick : new int[] {600, 1200, 1800}) {
            s.at(tick, () -> {
                int sum = 0;
                int count = 0;
                for (int x = 0; x <= 12; x++) {
                    for (int z = 0; z <= 12; z++) {
                        if (s.block(x, 0, z).getBlockData() instanceof org.bukkit.block.data.Ageable crop) {
                            sum += crop.getAge();
                            count++;
                        }
                    }
                }
                s.result("mean_age_" + tick, (double) sum / count);
            });
        }
    }

    private static void spawner(Stage s) {
        s.fill(0, 0, 0, 12, 5, 12, "stone");
        s.fill(1, 0, 1, 11, 4, 11, "air");
        s.set(6, 1, 6, "spawner");
        var state = (org.bukkit.block.CreatureSpawner) s.block(6, 1, 6).getState();
        state.setSpawnedType(org.bukkit.entity.EntityType.ZOMBIE);
        state.setMinSpawnDelay(20);
        state.setMaxSpawnDelay(60);
        state.setDelay(20);
        state.update(true, false);
        s.plugin.countSpawns(s, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER, true);
        s.at(1599, () -> s.result("spawned", s.plugin.spawns(s)));
    }

    private static void drops(Stage s) {
        for (Material material : new Material[] {Material.GRAVEL, Material.OAK_LEAVES}) {
            s.at(5, () -> {
                s.set(5, 0, 5, material.getKey().getKey());
                int hits = 0;
                for (int i = 0; i < 20_000; i++) {
                    for (ItemStack drop : s.block(5, 0, 5).getDrops()) {
                        hits += drop.getType() == Material.FLINT || drop.getType() == Material.OAK_SAPLING ? 1 : 0;
                    }
                }
                s.result(material.getKey().getKey(), hits / 20_000.0);
            });
        }
    }

    /** 玩家在 24 格以外的暗房。只計算敵對生物。 */
    private static void naturalSpawn(Stage s) {
        s.fill(-12, 0, -12, 20, 3, 20, "stone");
        s.fill(-11, 0, -11, 19, 2, 19, "air");
        s.plugin.countSpawns(s, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.NATURAL, false);
        double[] sum = {0, 0};
        s.sample(() -> {
            if (s.t > 600 && s.t % 20 == 0) {
                sum[0] += s.world.getNearbyEntities(s.at(6, 1, 6), 20, 4, 20, e -> e instanceof org.bukkit.entity.Monster).size();
                sum[1]++;
            }
        });
        s.at(1599, () -> s.result("mean_monsters", sum[0] / sum[1]));
    }

    // ---------------------------------------------------------------- 載入範圍的邊緣

    private static void edgeWire(Stage s) {
        // 座標 14 起是相鄰的區塊，30 起只載入但不執行，46 起沒有載入
        for (int x = 31; x <= 44; x++) {
            s.wire(x, 0, 5, "ew");
        }
        s.fill(30, -1, 5, 45, -1, 5, "obsidian");
        s.set(45, 24, 8, "stone");
        s.fill(44, 1, 8, 44, 24, 8, "vine[east=true]");
        s.pulse(30, 0, 5, 5, 15);
        s.at(20, () -> s.put(45, 24, 8, "air"));
        s.watchBox("w", 31, 0, 5, 44, 0, 5);
        s.watchBox("v", 44, 1, 8, 44, 24, 8);
        s.expect("w", 28);
        s.expect("v", 24);
    }

    private static void edgeProjectile(Stage s) {
        double[] speeds = {0.8, 2.5, 6};
        for (int i = 0; i < speeds.length; i++) {
            double speed = speeds[i];
            double z = 2.5 + i * 3;
            s.at(2, () -> s.spawn(Arrow.class, 2.5, 20, z, a -> a.setVelocity(new Vector(speed, 0.2, 0))));
        }
        s.watchEntities("e", 60, _ -> true);
        s.expect("e.arrow#1", 15);
        s.expect("e.arrow#3", 2);
    }

    private static void edgeTnt(Stage s) {
        s.at(2, () -> {
            tnt(s, 11.5, 20, 5.5, 10);
            for (int i = 0; i < 6; i++) {
                tnt(s, 12.0, 20, 5.2 + i * 0.1, 10);
            }
            s.spawn(RideableMinecart.class, 13.5, 24, 9.5, _ -> {});
            tnt(s, 13.2, 20, 5.5, 60);
        });
        s.watchEntities("e", 60, _ -> true);
        s.expect("e.tnt#8", 10);
    }
}
