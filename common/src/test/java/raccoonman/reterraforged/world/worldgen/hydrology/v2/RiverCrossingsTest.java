package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import org.junit.jupiter.api.Test;

class RiverCrossingsTest {
    private static final double WAVE = 200, SWING = 16, WIDTH = 14;

    /** A river of even bends that begins on its axis and turns to the right first. */
    private static double[][] winding(double step) {
        int n = 1 + (int) (800 / step);
        var line = new double[4][n];
        for (int i = 0; i < n; i++) {
            line[0][i] = 100 + i * step;
            line[1][i] = 400 + SWING * Math.sin(2 * Math.PI * i * step / WAVE);
            line[2][i] = WIDTH;
            line[3][i] = i == 0 ? 0 : line[3][i - 1] + Math.hypot(step, line[1][i] - line[1][i - 1]);
        }
        return line;
    }

    private static RiverCrossings of(double[][] line) {
        return RiverCrossings.of(i -> line[0][i], i -> line[1][i], i -> line[2][i], i -> line[3][i], line[0].length - 1);
    }

    @Test void aLineAndItsThinnedCopyCrossAtTheSamePlaces() {
        var dense = of(winding(1));
        var thin = of(winding(10));
        // The bends pass into each other every half wave. The first and the last half have no bend beside them.
        assertEquals(7, dense.count());
        assertEquals(7, thin.count());
        double half = winding(1)[3][100];
        for (int k = 0; k < 7; k++) {
            assertEquals((k + 1) * half + 0.5 * WIDTH, dense.at(k), 5, "crossing " + k);
            assertEquals(dense.at(k), thin.at(k), 4.5, "crossing " + k);
            assertEquals(dense.turn(k), thin.turn(k));
            if (k > 0) assertEquals(-dense.turn(k - 1), dense.turn(k));
            assertFalse(dense.bends((k + 1) * half));
            assertTrue(dense.bends((k + 0.5) * half));
        }
        assertEquals(Double.POSITIVE_INFINITY, dense.at(7));
    }

    @Test void theWaterSpreadsMostAtTheCrossingAndPressesOnTheOuterBankOfTheBendBelowIt() {
        for (double step : new double[] {1, 10}) {
            var bends = of(winding(step));
            double half = winding(1)[3][100];
            for (int k = 0; k < 6; k++) {
                double at = bends.at(k), most = at;
                for (double place = at - 0.4 * half; place <= at + 0.4 * half; place++) if (bends.strength(place) > bends.strength(most)) most = place;
                assertEquals(at, most, RiverTable.ROW_BLOCKS, "crossing " + k);
                assertTrue(bends.strength(at) > 0.05, bends.strength(at) + " at crossing " + k);
                double inside = at + 0.45 * half;
                assertTrue(bends.strength(inside) < 0.2 * bends.strength(at), bends.strength(inside) + " inside the bend");
                // The outer bank of a turn to the right is the left one.
                assertTrue(bends.press(inside, -bends.turn(k)) > 0.1, "outer bank " + bends.press(inside, -bends.turn(k)));
                assertEquals(0, bends.press(inside, bends.turn(k)));
            }
            assertEquals(bends.press(0, 1), bends.press(-50, 1));
        }
        for (double place : new double[] {-1, 0, 7, 1e6}) assertEquals(0, RiverCrossings.NONE.strength(place) + RiverCrossings.NONE.press(place, 1));
    }

    @Test void aStraightRiverAndOneThatTurnsOnlyOnceHaveNone() {
        var line = winding(4);
        java.util.Arrays.fill(line[1], 400);
        assertEquals(0, of(line).count());
        for (double at = 0; at < 800; at += 5) assertEquals(0, of(line).strength(at) + of(line).press(at, 1) + of(line).press(at, -1));
        for (int i = 0; i < line[0].length; i++) {
            double angle = i * 0.02;
            line[0][i] = 400 + 200 * Math.sin(angle);
            line[1][i] = 400 - 200 * Math.cos(angle);
        }
        assertEquals(0, of(line).count());
        for (double at = 0; at < 800; at += 5) assertEquals(0, of(line).strength(at), "at " + at);
    }

    /** The rows that the solve stores: a shallow at every crossing, a pool in every bend, and the deep line passes from bank to bank. */
    @Test void theRowsHaveTheirShallowAtTheCrossingAndTheirPoolInTheBend() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = winding(4);
        var drawn = new GateFixtures.Drawn();
        for (int i = 0; i < line[0].length; i++) drawn.at(line[0][i], line[1][i], 90, WIDTH);
        var v = GateFixtures.drawnVectors(flat, drawn);
        var rows = RiverTable.neutral(v, 1);
        java.util.Arrays.fill(rows.types.type(), (byte) RiverTypes.MEANDERING);
        java.util.Arrays.fill(rows.types.strength(), (byte) 255);
        RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null,
            BankMarks.Land.UNKNOWN);
        var crossings = of(line);
        for (int k = 1; k + 1 < crossings.count(); k++) {
            int row = (int) Math.round(crossings.at(k) / RiverTable.ROW_BLOCKS), next = (int) Math.round(crossings.at(k + 1) / RiverTable.ROW_BLOCKS);
            assertEquals(ColumnClass.PLACE_RIFFLE, rows.reach[row], "crossing " + k);
            assertEquals(ColumnClass.PLACE_POOL, rows.reach[(row + next) / 2], "bend after crossing " + k);
            assertTrue(rows.deepBy[(row + next) / 2] > rows.deepBy[row] + 8, "a pool is deeper than a shallow");
            assertTrue(rows.deepAt[(row + next) / 2] * crossings.turn(k) < 0, "the deep line runs along the outer bank");
            int shallows = 0;
            for (int i = row + 1; i <= next; i++) {
                if (rows.reach[i] == ColumnClass.PLACE_RIFFLE && rows.reach[i - 1] != ColumnClass.PLACE_RIFFLE) shallows++;
            }
            assertTrue(shallows <= 1, "no shallow inside the bend after crossing " + k);
        }
    }
}
