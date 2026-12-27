package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseSwingTest {
    private static final int LAST = 600;

    private static double[][] shape(BitSet fixed, CourseMotion.Banks banks) {
        var floor = new CourseValley(1200, 7, 1);
        double[][] rows = CourseMotionTest.straight(LAST + 1, 2, 7);
        fixed.set(0);
        fixed.set(LAST);
        int[] stations = new int[LAST + 1];
        Arrays.setAll(stations, i -> i);
        var land = new CourseLand(floor.rules, new double[][] {rows[X].clone(), rows[Z].clone()},
            ChannelNetwork.normals(rows), rows[BASE_WIDTH], fixed, null, 0, 0);
        Arrays.fill(land.freeLeft, 32);
        Arrays.fill(land.freeRight, 32);
        new CourseSwing(land, floor, banks, rows, stations, fixed, ChannelNetwork.arc(rows)).shape(42, true);
        return rows;
    }

    @Test void aSevenBlockStreamHasUnequalBendsAndAStraightApproachToShore() {
        double[][] rows = shape(new BitSet(), (q, line, i) -> null);
        int crossings = 0;
        double min = 0, max = 0;
        for (int i = 1; i < LAST; i++) {
            if (rows[Z][i - 1] * rows[Z][i] < 0) crossings++;
            min = Math.min(min, rows[Z][i]);
            max = Math.max(max, rows[Z][i]);
            assertEquals(80 - i * 0.001, rows[WATER][i], 1e-9);
        }
        assertTrue(crossings >= 18 && crossings < 46);
        assertTrue(min < -4 && max > 4);
        assertNotEquals(-min, max, 0.01);
        for (int i = LAST - 14; i <= LAST; i++) {
            double t = (LAST - i) / 14.0;
            assertEquals(rows[Z][LAST - 14] * t, rows[Z][i], 1e-9);
        }
    }

    @Test void neitherAnEstablishedBendNorARefusedBankMoves() {
        var fixed = new BitSet();
        fixed.set(150, 251);
        double[][] rows = shape(fixed, (q, line, i) -> q >= 360 && q <= 400 && line[Z][i] != 0 ? Refusal.HIGH_BANK : null);
        for (int i = 150; i <= 250; i++) {
            assertEquals(2 * i, rows[X][i]);
            assertEquals(0, rows[Z][i]);
        }
        for (int i = 360; i <= 400; i++) assertEquals(0, rows[Z][i]);
        assertTrue(Arrays.stream(rows[Z], 1, 140).anyMatch(z -> Math.abs(z) > 3));
    }
}
