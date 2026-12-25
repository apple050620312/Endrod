package io.github.apple050620312.lightcone.benchmark.load;

/**
 * 每塊地與每位玩家的位置。只由編號與間距決定，四種伺服器都相同。
 *
 * @param spacing 相鄰兩塊地的距離，單位是方塊。會直接影響分區伺服器能不能把玩家分到不同區域，所以由指令指定並寫進結果
 */
record Plots(int spacing) {

    static final int COLUMNS = 16;
    /** 集中時，相鄰玩家的距離與每排人數。 */
    static final int TOWN_GAP = 5;
    static final int TOWN_ROW = 12;

    Plots {
        if (spacing < 512 || spacing % 16 != 0) {
            throw new IllegalArgumentException("間距至少 512，而且要是 16 的倍數：" + spacing);
        }
    }

    record Spot(int x, int z) {

        Spot plus(final int dx, final int dz) {
            return new Spot(this.x + dx, this.z + dz);
        }
    }

    /** 第 index 塊地的中心。 */
    Spot plot(final int index) {
        return new Spot((index % COLUMNS - COLUMNS / 2) * this.spacing + 8, (index / COLUMNS - 6) * this.spacing + 8);
    }

    /** 集中時大家所在的地方，離所有的地都很遠。 */
    Spot town() {
        return new Spot(8, -10 * this.spacing + 8);
    }

    /** 分散時，玩家從自己那塊地的空曠處出發。 */
    Spot spreadPlayer(final int index) {
        return plot(index).plus(2, 2);
    }

    Spot townPlayer(final int index) {
        return town().plus(index % TOWN_ROW * TOWN_GAP - 30, index / TOWN_ROW * TOWN_GAP - 25);
    }
}
