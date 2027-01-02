package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The sand on the inner bank in the rows that the solve stores. */
class RiverSandTest {
    private static final double LENGTH = 1600, WAVE = 400;

    /** Rows of one river along the x axis. {@code swing} blocks of bends to either side, its width runs from {@code from} to {@code to}. */
    private static RiverTable rows(int kind, double swing, double from, double to, int seed) {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var drawn = new GateFixtures.Drawn();
        for (int i = 0; 4 * i <= LENGTH; i++) {
            drawn.at(100 + 4 * i, 400 + swing * Math.sin(2 * Math.PI * 4 * i / WAVE), 90, from + (to - from) * 4 * i / LENGTH);
        }
        var v = GateFixtures.drawnVectors(flat, drawn);
        var rows = RiverTable.neutral(v, 1);
        Arrays.fill(rows.types.type(), (byte) kind);
        Arrays.fill(rows.types.strength(), (byte) 255);
        RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, seed, null, SolveControl.NONE, null,
            BankMarks.Land.UNKNOWN);
        return rows;
    }

    private static double blocks(byte[] sand, int row) {
        return (sand[row] & 255) * RiverTable.FINE_BLOCKS;
    }

    @ParameterizedTest
    @ValueSource(ints = {RiverTypes.BRAIDED, RiverTypes.DESERT_GUEST, RiverTypes.MEANDERING})
    void theSandLiesOppositeTheDeepLineAndIsGoneWhereItChangesBanks(int kind) {
        int changes = 0, sand = 0;
        for (int seed = 1; seed <= 6; seed++) {
            for (double swing : new double[]{0, 8, 30}) {
                var rows = rows(kind, swing, 40, 40, seed);
                for (int row = 8; row + 8 < rows.rows(); row++) {
                    double left = blocks(rows.barLeft, row), right = blocks(rows.barRight, row);
                    assertTrue(left == 0 || right == 0);
                    if (left + right > 0) sand++;
                    String place = "seed " + seed + ", swing " + swing + ", row " + row;
                    // Beside a bar in mid-river the row holds the deep line of the main arm.
                    if (left + right > 1 && rows.islandHalf[row] == 0 && Math.abs(rows.deepAt[row]) > 12) {
                        assertEquals(left > 0, rows.deepAt[row] > 0, place + ": sand and deep water on one side");
                    }
                    double nextLeft = blocks(rows.barLeft, row + 1), nextRight = blocks(rows.barRight, row + 1);
                    if (left > 0 && nextRight > 0 || right > 0 && nextLeft > 0) {
                        changes++;
                        assertTrue(left + right <= 2 && nextLeft + nextRight <= 2, place + ": " + (left + right) + " blocks of sand on one bank, "
                            + (nextLeft + nextRight) + " on the other in the next row");
                    }
                }
            }
        }
        assertTrue(sand > 1000, sand + " rows with sand");
        assertTrue(kind == RiverTypes.MEANDERING || changes > 10, changes + " changes of bank from one row to the next");
    }

    @ParameterizedTest
    @ValueSource(ints = {RiverTypes.BRAIDED, RiverTypes.DESERT_GUEST, RiverTypes.MEANDERING})
    void theSandGrowsWithTheRiverAndNotAtOneWidth(int kind) {
        double most = 0;
        for (int seed = 1; seed <= 6; seed++) {
            var rows = rows(kind, 30, 17, 25, seed);
            for (int row = 8; row + 8 < rows.rows(); row++) {
                // An exposed bar runs out within two of its widths, that is up to three blocks from row to row.
                for (byte[] bank : new byte[][]{rows.barLeft, rows.barRight}) {
                    double change = Math.abs(blocks(bank, row + 1) - blocks(bank, row));
                    assertTrue(change <= 3.25, "seed " + seed + ", row " + row + ": " + blocks(bank, row) + " to " + blocks(bank, row + 1));
                    most = Math.max(most, blocks(bank, row));
                }
            }
        }
        assertTrue(most > 4, "Widest sand " + most);
    }
}
