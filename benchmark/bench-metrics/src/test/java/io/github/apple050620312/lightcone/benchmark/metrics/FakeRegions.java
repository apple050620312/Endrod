package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.Map;
import java.util.TreeMap;

/** 可以任意增減 region 的 {@link RegionSource}，單執行緒使用。 */
final class FakeRegions implements RegionSource {

    static final class Region {
        long tick;
        int players;
        int entities;
        int chunks = 100;
    }

    final Map<Long, Region> regions = new TreeMap<>();
    RuntimeException failure;

    Region add(final long key) {
        return this.regions.computeIfAbsent(key, ignored -> new Region());
    }

    @Override
    public String kind() {
        return "folia";
    }

    @Override
    public long currentRegionKey() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void snapshot(final Visitor visitor) {
        if (this.failure != null) {
            throw this.failure;
        }
        this.regions.forEach((key, region) ->
            visitor.visit(key, region.tick, region.players, region.entities, region.chunks));
    }
}
