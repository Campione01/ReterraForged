package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BendContinuityTest {
    // Five consecutive vertices, 3208..3212. The middle approach and the
    // downstream run both matter: neither a single corner nor a lone ramp suffices.
    private static FluvialReader.BendRuns bends(double inheritance) {
        var read = new ReadParameters();
        read.bendInherit = inheritance;
        return FluvialReader.bendRuns(read, new int[]{0, 5},
            new float[]{14592, 14584, 14576, 14568, 14560},
            new float[]{-18288, -18280, -18280, -18272, -18272},
            new float[]{294.96258545f, 273.9029541f, 262.56063843f, 226.08769226f, 220.76060486f},
            new float[]{5.35758209f, 5.36269379f, 5.27819252f, 5.37291718f, 5.3766017f});
    }

    @Test void aTributaryKeepsTwelveBlocksAtTheFirstContactOfItsBend() {
        var turn = new GateFixtures.Drawn().at(100, 100, 247, 10).at(140, 100, 247, 10)
            .at(140, 108, 235, 10).at(140, 140, 235, 10);
        var side = new GateFixtures.Drawn().at(140, 60, 247, 6).at(140, 100, 247, 6);
        var other = new GateFixtures.Drawn().at(300, 100, 247, 10).at(340, 100, 247, 10)
            .at(340, 108, 235, 10).at(340, 140, 235, 10);
        try (var reader = joined(turn, side, other)) {
            assertEquals(247, reader.effectiveLevel(0, 0.9));
            assertEquals(247, reader.effectiveLevel(1, 0));
            assertEquals(241, reader.effectiveLevel(1, 0.5));
            assertEquals(235, reader.effectiveLevel(1, 1));
            assertEquals(235, reader.effectiveLevel(6, 1));
        }
    }

    private static FluvialReader joined(GateFixtures.Drawn... lines) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "bendInherit", "1");
        var v = GateFixtures.drawnVectors(flat, lines);
        v.receiving[1] = 0;
        v.end[1] = ChannelVectors.END_JOIN;
        var rows = RiverTable.rowStarts(v.start, v.x, v.z);
        byte[] kinds = new byte[lines.length];
        java.util.Arrays.fill(kinds, (byte) RiverTypes.STEP_POOL);
        var table = RiverTable.of(v.start, v.x, v.z, RiverTable.neutralColumns(rows[lines.length], 1),
            java.util.Arrays.copyOf(rows, lines.length), kinds, new byte[lines.length]);
        return new FluvialReader(new StoredForm(flat.header, flat.tiles, v).withRiverTable(table));
    }

    @Test void aLeadCannotBorrowTheRemainingDropFromAJoinInTheGap() {
        var trunk = new GateFixtures.Drawn().at(80, 100, 247, 10).at(130, 100, 247, 10)
            .at(140, 100, 247, 10).at(140, 108, 235, 10);
        var feeder = new GateFixtures.Drawn().at(130, 60, 247, 6).at(130, 100, 247, 6);
        try (var reader = joined(trunk, feeder)) {
            assertEquals(247, reader.effectiveLevel(0, 1));
            assertEquals(247, reader.effectiveLevel(1, 0));
            assertEquals(243, reader.effectiveLevel(1, 0.2), 1e-9);
        }
    }

    @Test void theLeadIntoABendCannotLowerAForkOrItsReturn() {
        var parent = new GateFixtures.Drawn().at(100, 100, 90, 12).at(120, 100, 90, 12)
            .at(160, 100, 90, 12).at(162, 100, 90, 12).at(162, 109, 78, 12);
        var arm = new GateFixtures.Drawn().at(120, 100, 90, 6).at(130, 75, 90, 6)
            .at(150, 75, 90, 6).at(160, 100, 90, 6);
        try (var reader = joined(parent, arm)) {
            assertEquals(90, reader.effectiveLevel(1, 0));
            assertEquals(90, reader.effectiveLevel(1, 1));
            assertEquals(90, reader.effectiveLevel(5, 0));
            assertEquals(90, reader.effectiveLevel(7, 1));
        }
    }

    @Test void inheritedPlateauMeetsNextApproach() {
        var runs = bends(1);
        double begin = (runs.runEnd()[0] - runs.arcAt()[1]) / 8;
        double end = (runs.runStart()[1] - runs.arcAt()[1]) / 8;
        assertEquals(258.6336838178048, runs.effectiveLevel(0, 1, 0.25), 1e-9);
        assertEquals(245.80258467887163, runs.effectiveLevel(0, 1, end), 1e-9);
        for (double boundary : new double[]{begin, end}) {
            double left = runs.effectiveLevel(0, 1, boundary - 1e-10);
            assertEquals(left, runs.effectiveLevel(0, 1, boundary + 1e-10), 1e-8);
        }
        assertEquals(256.11249580331355, runs.effectiveLevel(0, 1, 0.375), 1e-9);
        double last = Double.POSITIVE_INFINITY;
        for (int q = 0; q < 4; q++) {
            for (int i = 0; i <= 256; i++) {
                double level = runs.effectiveLevel(0, q, i / 256.0);
                assertTrue(level <= last);
                last = level;
            }
        }
    }

    @Test void anUnbrokenApproachKeepsTheOriginalBits() {
        var runs = bends(1);
        assertEquals(0, runs.dropChange()[2]);
        double t = 0.5;
        double water = runs.water()[2] + t * (runs.water()[3] - runs.water()[2]);
        double at = runs.arcAt()[2] + t * (runs.arcAt()[3] - runs.arcAt()[2]);
        double lead = runs.runLevel()[2] + FluvialReader.BEND_LEAD_SLOPE * (runs.runStart()[2] - at);
        double expected = Math.max(Math.min(water, lead), water - runs.runDrop()[2]);
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(runs.effectiveLevel(0, 2, t)));
        assertNull(bends(-1).dropChange());
    }

    @Test void aBoundStepSplitsTheTwoProfilesBeforeBendsAreBuilt() {
        FluvialReader.LipBindings lips = (stream, route, surface) ->
            stream == 3 && route == 11 && surface == 12
                ? List.of(new FluvialReader.LipStep(stream, 5, 0.5, 106, 93)) : List.of();
        assertFalse(lips.steps(3, 11, 13).iterator().hasNext());
        var lip = lips.steps(3, 11, 12).iterator().next();
        assertFalse(lip.onLowerSide(5, Math.nextDown(0.5)));
        assertTrue(lip.onLowerSide(5, 0.5));
        // Two independent anchors at the same point. The reader must not
        // interpolate through the lip or carry a downstream drop across it.
        var runs = FluvialReader.bendRuns(new ReadParameters(), new int[]{0, 3, 6},
            new float[]{0, 0, 8, 8, 16, 16}, new float[]{0, 8, 8, 8, 8, 16},
            new float[]{110, 108, (float) lip.upperWater(), (float) lip.lowerWater(), 93, 93},
            new float[]{2, 2, 2, 2, 2, 2});
        double above = runs.effectiveLevel(0, 1, 1);
        double below = runs.effectiveLevel(1, 3, 0);
        assertEquals(13, above - below);
        assertEquals(above, runs.effectiveLevel(0, 1, 1 - 1e-9), 1e-8);
        assertEquals(below, runs.effectiveLevel(1, 3, 1e-9), 1e-8);
    }
}
