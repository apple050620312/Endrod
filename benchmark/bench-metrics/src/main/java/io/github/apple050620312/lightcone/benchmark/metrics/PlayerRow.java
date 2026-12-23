package io.github.apple050620312.lightcone.benchmark.metrics;

/** {@code players.ndjson} 一行裡和格編號無關的部分。 */
record PlayerRow(String player, long ticks, long nanos, long regionKey, int regionChanges, double x, double z) {

    /** 同一格內離線又重新加入時合併成一行；{@code later} 是較晚的那一段。 */
    PlayerRow plus(final PlayerRow later) {
        return new PlayerRow(this.player, this.ticks + later.ticks, this.nanos + later.nanos, later.regionKey,
            this.regionChanges + later.regionChanges, later.x, later.z);
    }
}
