package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseSwingTest {
    private static final int LAST = 600;

    private static double[][] shape(BitSet fixed, CourseMotion.Banks banks) {
        return shape(CourseMotionTest.straight(LAST + 1, 2, 7), fixed, banks);
    }

    /** Places where a line steps aside and runs on: two opposite turns of 35 degrees and more within 0.6 widths. */
    static List<Integer> jumps(double[][] rows) {
        double[] x = rows[X], z = rows[Z], arc = ChannelNetwork.arc(rows);
        double[] turn = new double[x.length];
        for (int i = 1; i + 1 < x.length; i++) {
            double ax = x[i] - x[i - 1], az = z[i] - z[i - 1], bx = x[i + 1] - x[i], bz = z[i + 1] - z[i];
            turn[i] = Math.toDegrees(Math.atan2(ax * bz - az * bx, ax * bx + az * bz));
        }
        var found = new ArrayList<Integer>();
        for (int i = 1; i + 1 < x.length; i++) {
            if (Math.abs(turn[i]) < 35) continue;
            for (int j = i + 1; j + 1 < x.length && arc[j] - arc[i] <= 0.6 * rows[WIDTH][i]; j++) {
                if (turn[i] * turn[j] < 0 && Math.abs(turn[j]) >= 35) found.add(i);
            }
        }
        return found;
    }

    /** East, a turn to the south by this many degrees, its radius in widths, and straight on. */
    static double[][] turn(int stations, double step, double width, int bend, double radiusWidths, double degrees) {
        double[][] rows = CourseMotionTest.straight(stations, step, width);
        double heading = 0;
        for (int i = 1; i < stations; i++) {
            if (i > bend) heading = Math.min(Math.toRadians(degrees), heading + step / (radiusWidths * width));
            rows[X][i] = rows[X][i - 1] + step * Math.cos(heading);
            rows[Z][i] = rows[Z][i - 1] + step * Math.sin(heading);
        }
        return rows;
    }

    private static double[][] shape(double[][] rows, BitSet fixed, CourseMotion.Banks banks) {
        int last = rows[X].length - 1;
        var floor = new CourseValley(1200, 7, 1);
        fixed.set(0);
        fixed.set(last);
        int[] stations = new int[last + 1];
        Arrays.setAll(stations, i -> i);
        var land = new CourseLand(floor.rules, new double[][] {rows[X].clone(), rows[Z].clone()},
            ChannelNetwork.normals(rows), rows[BASE_WIDTH], fixed, null, 0, 0);
        Arrays.fill(land.freeLeft, 32);
        Arrays.fill(land.freeRight, 32);
        new CourseSwing(land, floor, banks, rows, stations, fixed, ChannelNetwork.arc(rows)).shape(42, true);
        return rows;
    }

    @Test void aTightTurnBesideAHeldStationOpensWithoutTearingTheLine() {
        for (int held = 104; held <= 118; held += 2) {
            var fixed = new BitSet();
            fixed.set(60, held + 1);
            double[][] start = turn(240, 8, 40, 100, 1.5, 180), rows = shape(turn(240, 8, 40, 100, 1.5, 180), fixed, (q, line, i) -> null);
            for (int i = 60; i <= held; i++) {
                assertEquals(start[X][i], rows[X][i]);
                assertEquals(start[Z][i], rows[Z][i]);
            }
            assertEquals(List.of(), jumps(rows), "held to " + held);
            double beside = Math.hypot(rows[X][held + 1] - start[X][held + 1], rows[Z][held + 1] - start[Z][held + 1]);
            assertTrue(beside < 2, "The first free station beside " + held + " moved " + beside);
        }
        double[][] free = shape(turn(240, 8, 40, 100, 1.5, 90), new BitSet(), (q, line, i) -> null);
        assertEquals(List.of(), jumps(free));
        double tightest = 0;
        for (int i = 80; i < 160; i++) {
            tightest = Math.max(tightest, Math.abs(ChannelNetwork.menger(free[X], free[Z], i - 5, i, i + 5)) * 40);
        }
        assertTrue(tightest < 1 / 2.2, "Without a held station the turn opens to a radius of " + 1 / tightest + " widths");
    }

    /** Largest turn at one station in degrees. */
    static double sharpest(double[][] rows) {
        double sharpest = 0;
        for (int i = 1; i + 1 < rows[X].length; i++) {
            double ax = rows[X][i] - rows[X][i - 1], az = rows[Z][i] - rows[Z][i - 1];
            double bx = rows[X][i + 1] - rows[X][i], bz = rows[Z][i + 1] - rows[Z][i];
            sharpest = Math.max(sharpest, Math.abs(Math.toDegrees(Math.atan2(ax * bz - az * bx, ax * bx + az * bz))));
        }
        return sharpest;
    }

    @Test void theStationsOfATightBendDoNotFoldWhenItOpens() {
        for (double radius = 0.7; radius < 2; radius += 0.1) {
            for (int degrees = 90; degrees <= 210; degrees += 30) {
                double[][] rows = shape(turn(200, 3, 12, 90, radius, degrees), new BitSet(), (q, line, i) -> null);
                assertTrue(sharpest(rows) < 50, sharpest(rows) + " degrees at a bend of " + degrees + " and " + radius + " widths");
            }
        }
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
