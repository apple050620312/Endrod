package io.github.apple050620312.lightcone.benchmark.loadgen;

/** 移動方式。位置只由錨點與步數決定，沒有亂數。邊長 0 代表站著不動。 */
record Movement(int sideBlocks, double blocksPerTick) {
    static final Movement STAND = new Movement(0, 0);

    double dx(long step) {
        double d = along(step);
        int side = sideBlocks;
        return d < side ? d : d < 2 * side ? side : d < 3 * side ? 3 * side - d : 0;
    }

    double dz(long step) {
        double d = along(step);
        int side = sideBlocks;
        return d < side ? 0 : d < 2 * side ? d - side : d < 3 * side ? side : 4 * side - d;
    }

    /** 面向前進方向；站著不動時沿用伺服器給的角度。 */
    float yaw(long step, float standing) {
        if (sideBlocks == 0) {
            return standing;
        }
        return switch ((int) (along(step) / sideBlocks)) {
            case 0 -> -90;
            case 1 -> 0;
            case 2 -> 90;
            default -> 180;
        };
    }

    private double along(long step) {
        return sideBlocks == 0 ? 0 : step * blocksPerTick % (4 * sideBlocks);
    }
}
