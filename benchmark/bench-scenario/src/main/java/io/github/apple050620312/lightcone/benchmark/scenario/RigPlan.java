package io.github.apple050620312.lightcone.benchmark.scenario;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/** 一個地點的整套計數裝置，全部在同一個區塊內。 */
public record RigPlan(String site, int chunkX, List<Clock> clocks, List<Hopper> hoppers, int hopperItemsPerRig, String hopperItem) {

    static final String CONDUCTOR = "minecraft:smooth_stone";
    static final String STARTER = "minecraft:redstone_block";
    private static final String SUPPORT = "minecraft:glass";
    private static final int LAYER_HEIGHT = 3;
    private static final int CLOCKS_PER_LAYER = 4;
    private static final int HOPPERS_PER_ROW = 5;

    /**
     * 中繼器迴圈，所有延遲加起來等於週期，所以一個脈衝每繞一圈剛好在輸出點產生一次上升緣。
     *
     * @param starter 啟動時換成紅石磚 {@code pulseTicks} 個 tick，再換回導體
     * @param output 計數的中繼器
     */
    public record Clock(String rigId, int periodTicks, BlockPos starter, BlockPos output, int pulseTicks) {}

    /** 兩個漏斗互相面對，各自是對方的容器。{@code counted} 是計數的漏斗。 */
    public record Hopper(String rigId, int periodTicks, BlockPos counted, BlockPos partner) {}

    public int size() {
        return this.clocks.size() + this.hoppers.size();
    }

    static RigPlan create(final Scenario.Rigs rigs, final String site, final int chunkX, final BiConsumer<BlockPos, String> out) {
        final int baseY = ChunkPlan.GROUND_Y + rigs.offsetYBlocks();
        final List<Clock> clocks = new ArrayList<>();
        for (int i = 0; i < rigs.clocks(); ++i) {
            final BlockPos origin = new BlockPos(chunkX * 16, baseY + 1 + i / CLOCKS_PER_LAYER * LAYER_HEIGHT, i % CLOCKS_PER_LAYER * 4);
            clocks.add(clock(String.format("clock-%s-%02d", site, i), rigs.clockPeriodTicks(), origin, out));
        }
        final int layers = (rigs.clocks() + CLOCKS_PER_LAYER - 1) / CLOCKS_PER_LAYER;
        final List<Hopper> hoppers = new ArrayList<>();
        for (int i = 0; i < rigs.hoppers(); ++i) {
            final BlockPos counted = new BlockPos(chunkX * 16 + i % HOPPERS_PER_ROW * 3, baseY + 1 + layers * LAYER_HEIGHT, i / HOPPERS_PER_ROW * 2);
            final BlockPos partner = counted.offset(1, 0, 0);
            out.accept(counted, "minecraft:hopper[enabled=true,facing=east]");
            out.accept(partner, "minecraft:hopper[enabled=true,facing=west]");
            // 上方蓋住，漏斗就不會每次都搜尋掉落物
            out.accept(counted.offset(0, 1, 0), CONDUCTOR);
            out.accept(partner.offset(0, 1, 0), CONDUCTOR);
            hoppers.add(new Hopper(String.format("hopper-%s-%02d", site, i), rigs.hopperPeriodTicks(), counted, partner));
        }
        return new RigPlan(site, chunkX, List.copyOf(clocks), List.copyOf(hoppers), rigs.hopperItemsPerRig(), rigs.hopperItem());
    }

    /** 每個中繼器的延遲，單位是中繼器的一檔（2 tick）。數量一定是偶數而且至少 4 個。 */
    static int[] delays(final int periodTicks) {
        final int units = periodTicks / 2;
        final int count = Math.max(4, (units + 3) / 4 + 1 & ~1);
        final int[] out = new int[count];
        for (int i = 0; i < count; ++i) {
            out[i] = units / count + (i < units % count ? 1 : 0);
        }
        return out;
    }

    private static Clock clock(final String id, final int period, final BlockPos o, final BiConsumer<BlockPos, String> out) {
        final int[] delays = delays(period);
        final int row = (delays.length - 2) / 2;
        int next = 0;
        // 依訊號方向：往 +X 一排、轉角往 +Z、往 −X 一排、轉角往 −Z。facing 是輸入端的方向
        for (int x = 1; x <= row; ++x) {
            repeater(o.offset(x, 0, 0), "west", delays[next++], out);
        }
        repeater(o.offset(row + 1, 0, 1), "north", delays[next++], out);
        for (int x = row; x >= 1; --x) {
            repeater(o.offset(x, 0, 2), "east", delays[next++], out);
        }
        repeater(o.offset(0, 0, 1), "south", delays[next], out);
        out.accept(o, CONDUCTOR);
        out.accept(o.offset(row + 1, 0, 0), CONDUCTOR);
        out.accept(o.offset(row + 1, 0, 2), CONDUCTOR);
        out.accept(o.offset(0, 0, 2), CONDUCTOR);
        return new Clock(id, period, o, o.offset(1, 0, 0), period / 2);
    }

    private static void repeater(final BlockPos pos, final String facing, final int delay, final BiConsumer<BlockPos, String> out) {
        out.accept(pos, "minecraft:repeater[delay=" + delay + ",facing=" + facing + ",locked=false,powered=false]");
        out.accept(pos.offset(0, -1, 0), SUPPORT);
    }
}
