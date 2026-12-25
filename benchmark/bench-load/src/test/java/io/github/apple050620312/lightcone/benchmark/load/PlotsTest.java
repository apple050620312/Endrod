package io.github.apple050620312.lightcone.benchmark.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlotsTest {

    private static final Plots PLOTS = new Plots(2048);

    @Test
    void plotsAreFarApartAndAwayFromTown() {
        for (int i = 0; i < 200; i++) {
            for (int j = 0; j < i; j++) {
                assertTrue(distance(PLOTS.plot(i), PLOTS.plot(j)) >= PLOTS.spacing());
            }
            assertTrue(distance(PLOTS.plot(i), PLOTS.town()) >= 3 * PLOTS.spacing());
        }
    }

    @Test
    void townPlayersHaveTheirOwnSpotOnThePlatform() {
        final Set<Plots.Spot> spots = new HashSet<>();
        for (int i = 0; i < 120; i++) {
            final Plots.Spot at = PLOTS.townPlayer(i);
            assertTrue(spots.add(at));
            // 移動範圍 4 格，仍要在邊長 96 的平地上，而且不碰到 z = -32 以北的圍欄與 z = 32 以南的裝置
            assertTrue(Math.abs(at.x() - PLOTS.town().x()) <= 40);
            assertTrue(at.z() - PLOTS.town().z() >= -31 && at.z() + 4 - PLOTS.town().z() < 31);
        }
    }

    @Test
    void onlyBenchPlayersAreNumbered() {
        assertEquals(199, BenchLoadPlugin.number("b0199"));
        assertEquals(-1, BenchLoadPlugin.number("b01"));
        assertEquals(-1, BenchLoadPlugin.number("admin"));
    }

    private static double distance(final Plots.Spot a, final Plots.Spot b) {
        return Math.hypot(a.x() - b.x(), a.z() - b.z());
    }
}
