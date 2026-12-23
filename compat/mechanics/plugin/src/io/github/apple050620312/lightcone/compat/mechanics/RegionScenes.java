package io.github.apple050620312.lightcone.compat.mechanics;

import java.util.List;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.entity.Cow;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.RideableMinecart;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * 區域反覆合併與分割時持續運轉的機關。
 *
 * <p>同一座機關在每個地塊各蓋一座，標準答案共用一份，所以只記錄和座標無關的內容。
 */
final class RegionScenes {

    private RegionScenes() {}

    static List<Scene> all(int ticks) {
        return List.of(
            scene("clock", ticks, RegionScenes::clock),
            scene("observer", ticks, RegionScenes::observer),
            scene("burnout", ticks, RegionScenes::burnout),
            scene("hopper", ticks, RegionScenes::hopper),
            scene("furnace", ticks, RegionScenes::furnace),
            scene("brewing", ticks, RegionScenes::brewing),
            scene("fluid", ticks, RegionScenes::fluid),
            scene("piston", ticks, RegionScenes::piston),
            scene("minecart", ticks, RegionScenes::minecart),
            scene("entity_order", ticks, RegionScenes::entityOrder),
            scene("tick_order", ticks, RegionScenes::tickOrder),
            scene("ages", ticks, RegionScenes::ages),
            scene("tnt", ticks, RegionScenes::tnt),
            scene("daylight_phase", ticks, RegionScenes::daylightPhase));
    }

    private static Scene scene(String name, int ticks, Consumer<Stage> build) {
        return new Scene(name, Kind.REGION, ticks, false, build);
    }

    private static void clock(Stage s) {
        Scenes.repeaterRing(s, 5, 5);
        s.watchBlock("r1", 6, 0, 5);
        s.watchBlock("r4", 5, 0, 6);
        s.expect("r1", s.ticks / 10 - 2);
    }

    private static void observer(Stage s) {
        s.set(5, 0, 5, "observer[facing=east]");
        s.at(3, () -> s.put(6, 0, 5, "observer[facing=west]"));
        // 變化太密，只記錄每 100 個 tick 亮了幾個 tick，以及每次亮起的間隔有沒有改變
        int[] on = {0};
        int[] rise = {0, 0};
        boolean[] before = {false};
        s.sample(() -> {
            boolean powered = ((org.bukkit.block.data.Powerable) s.block(5, 0, 5).getBlockData()).isPowered();
            on[0] += powered ? 1 : 0;
            if (powered && !before[0]) {
                int gap = s.t - rise[0];
                if (gap != rise[1]) {
                    s.record("period", s.t + ":" + gap);
                }
                rise[0] = s.t;
                rise[1] = gap;
            }
            before[0] = powered;
            if (s.t % 100 == 0) {
                s.record("on", String.valueOf(on[0]));
            }
        });
        s.expect("on", s.ticks / 100 - 1);
        s.expect("period", 1);
    }

    /** 紅石火把先被連續切換到燒毀，160 個 tick 後恢復，再重來。 */
    private static void burnout(Stage s) {
        Scenes.torch(s, 5, 5);
        for (int start = 5; start + 260 < s.ticks; start += 260) {
            for (int i = 0; i < 12; i++) {
                s.pulse(4, 0, 5, start + i * 6, start + 3 + i * 6);
            }
        }
        s.watchBlock("torch", 6, 1, 5);
        s.expect("torch", 40);
    }

    /** 五個漏斗接成一圈，一個物品不停繞行，另外有一條漏斗鏈。 */
    private static void hopper(Stage s) {
        s.set(5, 0, 5, "hopper[facing=east]");
        s.set(6, 0, 5, "hopper[facing=south]");
        s.set(6, 0, 6, "hopper[facing=west]");
        s.set(5, 0, 6, "hopper[facing=north]");
        s.item(5, 0, 5, 0, Material.DIAMOND, 1);
        s.watchInventory("ring", 5, 0, 5);
        s.set(5, 1, 10, "chest");
        for (int x = 5; x <= 8; x++) {
            s.set(x, 0, 10, "hopper[facing=east]");
        }
        s.set(9, 0, 10, "chest");
        s.at(1, () -> {
            for (int slot = 0; slot < 5; slot++) {
                s.item(5, 1, 10, slot, Material.COBBLESTONE, 64);
            }
        });
        s.watch("out", () -> s.inventory(9, 0, 10).all(Material.COBBLESTONE).values().stream().mapToInt(i -> i.getAmount()).sum());
        s.expect("ring", s.ticks / 20);
        s.expect("out", s.ticks / 8 - 10);
    }

    private static void furnace(Stage s) {
        s.set(5, 0, 5, "furnace");
        s.set(7, 0, 5, "blast_furnace");
        Scenes.fillFurnace(s, 5, 0, 5, Material.COBBLESTONE, 64, Material.COAL, 8);
        Scenes.fillFurnace(s, 7, 0, 5, Material.RAW_IRON, 64, Material.STICK, 64);
        for (int x : new int[] {5, 7}) {
            var f = (org.bukkit.block.Furnace) s.block(x, 0, 5).getState(false);
            // 每個 tick 都檢查，但只在步調不對時寫入，紀錄才不會太長
            int[] before = {-1, -1};
            s.sample(() -> {
                var now = (org.bukkit.block.Furnace) s.block(x, 0, 5).getState(false);
                int burn = now.getBurnTime();
                int cook = now.getCookTime();
                if (s.t > 2 && burn != before[0] - 1 && burn < before[0]) {
                    s.record("burn_jump" + x, s.t + ":" + before[0] + "->" + burn);
                }
                if (s.t > 2 && cook != before[1] + 1) {
                    s.record("cook_turn" + x, s.t + ":" + before[1] + "->" + cook);
                }
                before[0] = burn;
                before[1] = cook;
            });
            s.watchInventory("inv" + x, f.getInventory());
        }
        s.expect("inv5", s.ticks / 200 - 1);
        s.expect("inv7", s.ticks / 100 - 1);
    }

    private static void brewing(Stage s) {
        s.set(5, 0, 5, "brewing_stand");
        for (int start = 2; start + 410 < s.ticks; start += 430) {
            s.at(start, () -> {
                s.inventory(5, 0, 5).clear();
                Scenes.fillBrewing(s, 5, 0, 5);
            });
        }
        s.watch("brew", () -> {
            int time = ((org.bukkit.block.BrewingStand) s.block(5, 0, 5).getState(false)).getBrewingTime();
            return (time + 24) / 25 + ";" + Stage.text(s.inventory(5, 0, 5));
        });
        s.expect("brew", 30);
    }

    private static void fluid(Stage s) {
        s.fill(1, 0, 4, 12, 0, 6, "stone");
        s.fill(2, 0, 5, 11, 0, 5, "air");
        s.fill(1, 0, 9, 12, 0, 11, "stone");
        s.fill(2, 0, 10, 11, 0, 10, "air");
        for (int start = 5; start + 100 < s.ticks; start += 100) {
            s.at(start, () -> s.put(2, 0, 5, "water"));
            s.at(start + 50, () -> s.put(2, 0, 5, "air"));
        }
        for (int start = 5; start + 400 < s.ticks; start += 400) {
            s.at(start, () -> s.put(2, 0, 10, "lava"));
            s.at(start + 180, () -> s.put(2, 0, 10, "air"));
        }
        s.watchBlock("water5", 5, 0, 5);
        s.watchBlock("water9", 9, 0, 5);
        s.watchBlock("lava4", 4, 0, 10);
        s.expect("water9", s.ticks / 100);
        s.expect("lava4", 4);
    }

    private static void piston(Stage s) {
        Scenes.repeaterRing(s, 3, 5);
        Scenes.ringOutput(s, 5, 5);
        s.set(7, 0, 5, "sticky_piston[facing=east]");
        s.set(8, 0, 5, "slime_block");
        s.spawn(RideableMinecart.class, 8.5, 1.0, 5.5, _ -> {});
        s.watchBlock("near", 8, 0, 5);
        s.watchBlock("far", 9, 0, 5);
        s.expect("near", s.ticks / 10 - 4);
    }

    private static void minecart(Stage s) {
        s.fill(1, 0, 3, 9, 0, 3, "powered_rail[shape=east_west,powered=true]");
        s.fill(1, 0, 8, 9, 0, 8, "powered_rail[shape=east_west,powered=true]");
        s.fill(0, 0, 4, 0, 0, 7, "rail[shape=north_south]");
        s.fill(10, 0, 4, 10, 0, 7, "rail[shape=north_south]");
        s.set(0, 0, 3, "rail[shape=south_east]");
        s.set(10, 0, 3, "rail[shape=south_west]");
        s.set(0, 0, 8, "rail[shape=north_east]");
        s.set(10, 0, 8, "rail[shape=north_west]");
        s.fill(1, -1, 3, 9, -1, 3, "redstone_block");
        s.fill(1, -1, 8, 9, -1, 8, "redstone_block");
        s.set(5, -1, 8, "obsidian");
        s.set(5, 0, 8, "detector_rail[shape=east_west]");
        RideableMinecart cart = s.spawn(RideableMinecart.class, 4.5, 0.0625, 3.5, c -> c.setVelocity(new Vector(0.4, 0, 0)));
        s.round(5);
        s.watchBlock("detector", 5, 0, 8);
        s.sample(() -> {
            if (s.t % 20 == 0) {
                s.record("cart", s.text(cart));
            }
        });
        s.expect("detector", s.ticks / 60);
        s.expect("cart", s.ticks / 20 - 2);
    }

    /** 兩台漏斗礦車搶同一個大箱子的物品，誰先拿到取決於實體的執行順序。 */
    private static void entityOrder(Stage s) {
        s.set(5, 1, 5, "chest[facing=north,type=left]");
        s.set(6, 1, 5, "chest[facing=north,type=right]");
        s.fill(4, 0, 5, 7, 0, 5, "stone");
        s.fill(5, 0, 5, 6, 0, 5, "rail[shape=east_west]");
        // 先放一個實體再移除，讓清單內部的排列和加入順序不同
        RideableMinecart extra = s.spawn(RideableMinecart.class, 1.5, 0, 1.5, _ -> {});
        HopperMinecart[] carts = new HopperMinecart[2];
        for (int i = 0; i < 2; i++) {
            carts[i] = s.spawn(HopperMinecart.class, 5.5 + i, 0.0625, 5.5, _ -> {});
        }
        s.at(5, extra::remove);
        s.every(20, 60, () -> {
            for (HopperMinecart cart : carts) {
                cart.getInventory().clear();
            }
            s.item(5, 1, 5, 0, Material.DIAMOND, 7);
        });
        for (int i = 0; i < 2; i++) {
            s.watchInventory("cart" + i, carts[i].getInventory());
        }
        s.expect("cart", s.ticks / 60 * 6);
    }

    /** 兩個投擲器在同一個 tick 觸發，先後順序決定物品放進箱子的哪一格。 */
    private static void tickOrder(Stage s) {
        s.set(5, 0, 5, "dropper[facing=east]");
        s.set(6, 0, 5, "chest");
        s.set(7, 0, 5, "dropper[facing=west]");
        s.every(10, 40, () -> {
            s.inventory(6, 0, 5).clear();
            s.item(5, 0, 5, 0, Material.DIAMOND, 1);
            s.item(7, 0, 5, 0, Material.EMERALD, 1);
            boolean leftFirst = s.t / 40 % 2 == 0;
            s.put(leftFirst ? 5 : 7, 1, 5, "redstone_block");
            s.put(leftFirst ? 7 : 5, 1, 5, "redstone_block");
        });
        s.every(20, 40, () -> {
            s.put(5, 1, 5, "air");
            s.put(7, 1, 5, "air");
        });
        s.watchInventory("chest", 6, 0, 5);
        s.expect("chest", s.ticks / 40);
    }

    /** 相對計數：年齡、成長與藥水剩餘時間，每個 tick 剛好前進 1。 */
    private static void ages(Stage s) {
        Cow cow = s.spawn(Cow.class, 5.5, 0, 5.5, c -> {
            c.setAI(false);
            c.setBaby();
            c.setAge(-100_000);
            c.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 100_000, 0));
        });
        RideableMinecart cart = s.spawn(RideableMinecart.class, 9.5, 0, 9.5, _ -> {});
        s.watch("cow_lived", () -> cow.getTicksLived() - s.t);
        s.watch("cow_growth", () -> cow.getAge() + 100_000 - s.t);
        s.watch("effect", () -> cow.getPotionEffect(PotionEffectType.SPEED).getDuration() - 100_000 + s.t);
        s.watch("cart_lived", () -> cart.getTicksLived() - s.t);
        s.sample(() -> {
            if (s.t % 200 == 0) {
                s.record("alive", (cow.isValid() && cart.isValid()) + ":" + s.t);
            }
        });
        s.expect("alive", s.ticks / 200 - 1);
    }

    /** 兩個 TNT 推動第三個，記錄它爆炸前的位置。 */
    private static void tnt(Stage s) {
        s.round(5);
        s.every(20, 100, () -> {
            TNTPrimed[] all = new TNTPrimed[3];
            double[][] spots = {{5.5, 5.5, 40}, {6.6, 5.9, 40}, {7.4, 6.8, 60}};
            for (int i = 0; i < 3; i++) {
                int fuse = (int) spots[i][2];
                all[i] = s.spawn(TNTPrimed.class, spots[i][0], 0, spots[i][1], tnt -> tnt.setFuseTicks(fuse));
            }
            int start = s.t;
            s.at(start + 50, () -> s.record("pushed", start + ":" + s.text(all[2])));
            s.at(start + 70, () -> s.record("left", start + ":" + all[2].isValid()));
        });
        s.expect("pushed", s.ticks / 100 - 1);
    }

    /**
     * 日光感測器每 20 個 tick 更新一次。反覆遮住再打開，每次輸出改變時，和第一次的間隔應該是 20 的倍數。
     */
    private static void daylightPhase(Stage s) {
        s.set(5, 0, 5, "daylight_detector");
        s.every(10, 80, () -> s.fill(3, 3, 3, 7, 3, 7, "stone"));
        s.every(50, 80, () -> s.fill(3, 3, 3, 7, 3, 7, "air"));
        String[] before = {null};
        int[] first = {-1};
        int[] count = {0};
        s.sample(() -> {
            if (s.t == 0) {
                s.record("phase", "0");
            }
            String now = Stage.text(s.block(5, 0, 5).getBlockData());
            if (before[0] != null && !now.equals(before[0])) {
                if (first[0] < 0) {
                    first[0] = s.t;
                }
                count[0]++;
                s.record("phase", String.valueOf((s.t - first[0]) % 20));
            }
            before[0] = now;
            if (s.t == s.ticks && count[0] < s.ticks / 80) {
                s.fail("日光感測器只變化 " + count[0] + " 次");
            }
        });
    }
}
