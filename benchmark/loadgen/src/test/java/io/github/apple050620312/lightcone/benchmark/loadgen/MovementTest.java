package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MovementTest {
    @Test
    void squareGoesPlusXPlusZMinusXMinusZ() {
        Movement square = new Movement(4, 0.25);
        double[][] expected = {{0, 0, 0}, {8, 2, 0}, {16, 4, 0}, {24, 4, 2}, {32, 4, 4}, {40, 2, 4}, {48, 0, 4},
            {56, 0, 2}, {64, 0, 0}, {72, 2, 0}};
        for (double[] e : expected) {
            assertEquals(e[1], square.dx((long) e[0]), "x " + e[0]);
            assertEquals(e[2], square.dz((long) e[0]), "z " + e[0]);
        }
        assertEquals(-90, square.yaw(8, 5));
        assertEquals(0, square.yaw(24, 5));
        assertEquals(90, square.yaw(40, 5));
        assertEquals(180, square.yaw(56, 5));
    }

    @Test
    void neverMovesFartherThanOneStep() {
        Movement square = new Movement(7, 0.28);
        for (long i = 0; i < 1000; i++) {
            double distance = Math.hypot(square.dx(i + 1) - square.dx(i), square.dz(i + 1) - square.dz(i));
            assertEquals(true, distance <= 0.28 + 1e-9, "step " + i);
        }
    }

    @Test
    void standStaysOnAnchor() {
        assertEquals(0, Movement.STAND.dx(123));
        assertEquals(0, Movement.STAND.dz(123));
        assertEquals(12, Movement.STAND.yaw(123, 12));
    }
}
