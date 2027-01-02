package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RiverRidgeTest {
    private static FluvialReader bend(int width, int turn, int shelf) {
        return bend(width, turn, shelf, true);
    }

    private static FluvialReader bend(int width, int turn, int shelf, boolean moving) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = new GateFixtures.Drawn().at(100, 400, 90, width)
            .to(400, 400, 90, width, 20).to(400, 700, 90, width, 20);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        Arrays.fill(rows.scroll, (byte) turn);
        Arrays.fill(rows.bankRight, (byte) 0);
        Arrays.fill(rows.barRight, (byte) (shelf / RiverTable.FINE_BLOCKS));
        if (shelf > 0) Arrays.fill(rows.causes, (byte) (RiverTable.CAUSE_BAR << RiverTable.CAUSE_RIGHT_SHIFT));
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows);
        form.header.read.softWaters = moving;
        return new FluvialReader(form);
    }

    @Test void theTwoBanksRotateWithTheBendAndOnlyTheInsideCarriesSand() {
        try (var r = bend(30, 127, 0, false)) {
            check(r, 3, 15, 0);
        }
        try (var r = bend(30, 50, 0, false)) {
            check(r, 2, 15, 0);
        }
        try (var r = bend(30, 127, 15, false)) {
            check(r, 2, 15, 15);
        }
    }

    @Test void eachLegMeasuresTheSameCrestsFromItsOwnMovingEdge() {
        movingBend(127, 0, 3);
        movingBend(50, 0, 2);
        movingBend(127, 15, 2);
    }

    private static void movingBend(int turn, int shelf, int expected) {
        try (var r = bend(30, turn, shelf); var plain = bend(30, 0, shelf)) {
            var section = new RiverEdges();
            var p = new BlockSample();
            var bank = new BlockSample();
            for (boolean south : new boolean[]{false, true}) {
                int crests = 0, last = -1, top = 0;
                // Start before the first crest even on the retreating shore.
                for (int offset = 7; offset <= 41; offset++) {
                    int d = 15 + offset;
                    int x = south ? 400 - d : 308, z = south ? 492 : 400 + d;
                    double edge = RiverBandTest.edge(r, section, 0, x, z);
                    r.sampleForPlacement(x, z, 92, p);
                    double flank = 2.5 * Math.min(1, turn / 127.0 / 0.65);
                    double nearest = Double.POSITIVE_INFINITY;
                    for (int k = 0; k < expected; k++) nearest = Math.min(nearest, Math.abs(edge - (10 + 8 * k)));
                    double rise = Planform.smooth((flank - nearest) / (0.32 * flank));
                    // The moving beach can reach between the ridges. There the
                    // same section without scrolls gives the unraised ground.
                    plain.sampleForPlacement(x, z, 92, bank);
                    assertEquals(rise == 0 ? bank.height : 92 + rise, p.height, "ridge at " + x + "," + z);
                    if (p.height > 92) {
                        assertTrue(edge + shelf <= 40);
                        assertEquals(ColumnClass.PLACE_NONE, ColumnClass.place(p.columnClass));
                        assertEquals(ColumnClass.GRAIN_FINE_SAND, ColumnClass.grain(p.columnClass));
                        assertEquals(7, ColumnClass.strength(p.columnClass));
                        if (last + 1 < offset) {
                            assertTrue(offset - last >= 3, "two low blocks between ridges");
                            crests++;
                        }
                        last = offset;
                        if (p.height == 93) top++;
                    }
                    r.sample(south ? 400 + d : 308, south ? 492 : 400 - d, 92, p);
                    assertEquals(92, p.height);
                }
                assertEquals(expected, crests);
                assertTrue(top >= 2 * expected);
            }
        }
    }

    @Test void straightAndNarrowReachesKeepThePlain() {
        try (var r = bend(30, 0, 0)) {
            check(r, 0, 15, 0);
        }
        try (var r = hairpin(48, 20)) {
            for (byte mark : r.v.table.scroll) assertEquals(0, mark);
        }
    }

    private static FluvialReader hairpin(int radius, int width) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        var line = new GateFixtures.Drawn().at(100, 300, 90, width).to(360, 300, 90, width, 8);
        for (int i = 1; i <= 36; i++) {
            double angle = i * Math.PI / 36;
            double w = 20 + (width - 20) * Math.clamp((Math.abs(i - 18) - 8) / 10.0, 0, 1);
            line.at(360 + radius * Math.sin(angle), 300 + radius * (1 - Math.cos(angle)), 90, w);
        }
        line.to(100, 300 + 2 * radius, 90, width, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        rows.types.strength()[0] = (byte) 255;
        RiverRows.write(rows, v, Collections.singletonList(new ChannelNetwork.Stream()), null, 1, null, SolveControl.NONE, null, BankMarks.Land.UNKNOWN);
        return new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows));
    }

    @Test void onePairRoundsThePinchedApexAndTapersBeforeEitherStraightLeg() {
        try (var r = hairpin(48, 32)) {
            var p = new BlockSample();
            int bands = 0;
            boolean raised = false;
            for (int x = 394; x >= 372; x--) {
                r.sampleForPlacement(x, 348, 92, p);
                boolean crest = p.height > 92;
                if (crest && !raised) bands++;
                raised = crest;
            }
            assertEquals(2, bands, "two crests even where the river narrows to twenty");
            for (int z : new int[]{332, 364}) {
                r.sampleForPlacement(383, z, 92, p);
                assertTrue(p.height > 92, "the first crest bends round the top");
            }
            for (int z = 320; z <= 376; z++) {
                r.sample(308, z, 92, p);
                assertTrue(p.height <= 92, "no second bundle along either approach");
            }
            int peak = 0;
            double previous = 0;
            for (int i = 0; i < r.v.table.rows(); i++) {
                double power = Math.abs(r.v.table.scroll[i]) / 127.0;
                double span = 5 * Math.min(1, power / 0.65);
                assertTrue(Math.abs(span - previous) <= RiverTable.ROW_BLOCKS);
                previous = span;
                if (r.v.table.scroll[i] > r.v.table.scroll[peak]) peak = i;
            }
            assertEquals(260 + 24 * Math.PI, peak * RiverTable.ROW_BLOCKS, 6);
        }
    }

    @Test void aTightBendWithRoomForOnlyOneArcGetsNone() {
        try (var r = hairpin(23, 32)) {
            for (byte mark : r.v.table.scroll) assertEquals(0, mark);
        }
    }

    @Test void theReturnLegOwnsItsGroundEvenWhenTheOppositeBankWouldRaiseIt() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 300, 90, 30).to(400, 300, 90, 30, 10)
            .to(400, 360, 90, 30, 10).to(100, 360, 90, 30, 10);
        var v = GateFixtures.drawnVectors(flat, line);
        var rows = RiverTable.neutral(v, 1);
        rows.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(rows.scroll, 0, 75, (byte) 127);
        Arrays.fill(rows.reach, (byte) ColumnClass.PLACE_BED);
        try (var r = new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(rows))) {
            var p = new BlockSample();
            r.sample(220, 325, 92, p);
            assertEquals(93, p.height);
            r.sample(220, 333, 92, p);
            assertEquals(92, p.height);
        }
    }

    private static void check(FluvialReader r, int expected, int half, int shelf) {
        var p = new BlockSample();
        int crests = 0, last = -1, top = 0;
        for (int edge = 10; edge <= 41; edge++) {
            int d = half + edge;
            r.sampleForPlacement(308, 400 + d, 92, p);
            double height = p.height;
            assertTrue(height >= 92 && height <= 93);
            if (height > 92) {
                assertTrue(edge + shelf <= 40);
                assertEquals(ColumnClass.PLACE_NONE, ColumnClass.place(p.columnClass));
                assertEquals(ColumnClass.GRAIN_FINE_SAND, ColumnClass.grain(p.columnClass));
                assertEquals(7, ColumnClass.strength(p.columnClass));
                if (last + 1 < edge) {
                    assertTrue(edge - last >= 3, "two low blocks between ridges");
                    crests++;
                }
                last = edge;
                if (height == 93) top++;
            }
            r.sample(400 - d, 492, 92, p);
            assertEquals(height, p.height);
            r.sample(308, 400 - d, 92, p);
            assertEquals(92, p.height);
        }
        assertEquals(expected, crests);
        assertTrue(top >= 2 * expected);
    }
}
