package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeltaLandTest {
    @Test void aDryMouthFillMeetsTheLastStepAcrossACellBoundary() {
        var ground = GateFixtures.flatForm(0, null, 0, 0);
        var line = new GateFixtures.Drawn().at(100, 200, 41, 10).at(143, 200, 41, 10)
            .at(144, 200, 40, 10).at(180, 200, 40, 10);
        var v = GateFixtures.drawnVectors(ground, line);
        var form = new StoredForm(ground.header, ground.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        var fill = new DeltaColumns.Builder();
        short land = DeltaColumns.encode(DeltaColumns.LAND, 17 * DeltaColumns.HEIGHT_QUANTUM);
        short arm = DeltaColumns.encode(DeltaColumns.ARM, -2);
        fill.put(144, 200, land, 0);
        fill.put(145, 200, land, 0);
        fill.put(144, 201, arm, 4);
        try (var reader = new FluvialReader(form)) {
            assertEquals(1, fill.sealBanks(reader));
        }
        assertEquals(land, fill.at(145, 200));
        assertEquals(arm, fill.at(144, 201));
        var out = new BlockSample();
        try (var reader = new FluvialReader(form.withDeltas(fill.build(), form.tiles))) {
            reader.sample(143, 200, 45, out);
            assertEquals(BlockSample.CHANNEL, out.landform);
            assertEquals(41, out.water);
            reader.sample(144, 200, 45, out);
            assertEquals(BlockSample.DELTA, out.landform);
            assertTrue(Double.isNaN(out.water));
            assertEquals(41, out.height);
            reader.sample(145, 200, 45, out);
            assertEquals(40 + 17 * DeltaColumns.HEIGHT_QUANTUM, out.height);
        }
    }

    @Test void aFoldedArmKeepsTheFirstNearestPointAcrossTheWholePiece() {
        double[] x = {-24, -10, -6, -2, 2, 6, 10, 10, 6, 2, -2, -6, -10, -24};
        double[] z = {-5, -5, -5, -5, -5, -5, -5, 5, 5, 5, 5, 5, 5, 5};
        var lines = new DeltaLines(x, z, 8, 2, java.util.List.of());
        var cell = lines.new Reach();
        var piece = lines.new Reach();
        cell.enter(0, 0, 10.7);
        piece.enter(0, 0, 10.7);
        piece.closer(new int[] {0}, 1, 0, 0, 2.84);
        for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
            cell.at(0, i, j);
            piece.at(0, i, j);
            assertEquals(cell.distance[0], piece.distance[0]);
            assertEquals(cell.along[0], piece.along[0]);
        }
        piece.at(0, 0, 0);
        assertEquals(24, piece.along[0]);
    }

    @Test void aDistantRunDoesNotHideTheReturnOfAnArmAtTheEdgeOfACell() {
        double[] x = new double[25], z = new double[25];
        for (int i = 0; i <= 12; i++) {
            x[i] = x[24 - i] = 8 * i;
            z[24 - i] = 16;
        }
        var lines = new DeltaLines(x, z, 8, 2, java.util.List.of());
        var reach = lines.new Reach();
        reach.enter(0, 0, 10.7);
        reach.at(0, 0, 10);
        assertEquals(6, reach.distance[0]);
        assertEquals(lines.lines.getFirst().along[24], reach.along[0]);
    }

    private static final int SIDE = 64, MIDDLE = 32, RADIUS = 25;

    /** A bay in the east side of a round delta, nearly half as wide as the delta. */
    private static boolean bay(int x, int z) { return x > MIDDLE - 15 && Math.abs(z - MIDDLE) < 12; }

    private static double oneBody(boolean bay) {
        var land = new BitSet();
        for (int at = 0; at < SIDE * SIDE; at++) {
            int x = at % SIDE, z = at / SIDE;
            boolean disc = (x - MIDDLE) * (x - MIDDLE) + (z - MIDDLE) * (z - MIDDLE) <= RADIUS * RADIUS;
            if (disc && !(bay && bay(x, z))) land.set(at);
        }
        return DeltaLand.oneBody(SIDE, land, new BitSet(), new BitSet());
    }

    @Test void aWideBaySetsADeltaBackAndAFullDiscIsOneBody() {
        assertEquals(1.0, oneBody(false));
        double divided = oneBody(true);
        assertTrue(divided > 0 && divided < 0.9, () -> "a wide bay counts for nothing: " + divided);
    }
}
