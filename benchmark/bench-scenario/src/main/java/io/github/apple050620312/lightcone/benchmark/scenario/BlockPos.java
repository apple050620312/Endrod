package io.github.apple050620312.lightcone.benchmark.scenario;

public record BlockPos(int x, int y, int z) implements Comparable<BlockPos> {

    @Override
    public int compareTo(final BlockPos other) {
        int order = Integer.compare(this.y, other.y);
        if (order == 0) {
            order = Integer.compare(this.z, other.z);
        }
        return order == 0 ? Integer.compare(this.x, other.x) : order;
    }

    public BlockPos offset(final int dx, final int dy, final int dz) {
        return new BlockPos(this.x + dx, this.y + dy, this.z + dz);
    }
}
