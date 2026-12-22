package io.papermc.paper.threadedregions;

/** 測試替身：只有量測外掛用到的成員。 */
public final class TickRegions {

    private TickRegions() {
    }

    public static final class TickRegionData implements ThreadedRegionizer.ThreadedRegionData {

        private final long tick;
        private final RegionStats stats;

        public TickRegionData(final long tick, final RegionStats stats) {
            this.tick = tick;
            this.stats = stats;
        }

        public long getCurrentTick() {
            return this.tick;
        }

        public RegionStats getRegionStats() {
            return this.stats;
        }
    }

    public static final class RegionStats {

        private final int players;
        private final int entities;
        private final int chunks;

        public RegionStats(final int players, final int entities, final int chunks) {
            this.players = players;
            this.entities = entities;
            this.chunks = chunks;
        }

        public int getPlayerCount() {
            return this.players;
        }

        public int getEntityCount() {
            return this.entities;
        }

        public int getChunkCount() {
            return this.chunks;
        }
    }
}
