package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MouthBeachTest {
    private static final int MOUTH = 400, SIDE = 64, FRONT = 16;

    @Test
    void sandHugsTheOpenFrontInPatchesAndDoesNotTraceHolesOrArms() {
        var form = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1");
        double sea = form.header.seaLevel;
        for (int direction = 0; direction < 4; direction++) {
            int dx = direction == 0 ? 1 : direction == 2 ? -1 : 0;
            int dz = direction == 1 ? 1 : direction == 3 ? -1 : 0;
            var line = new GateFixtures.Drawn().at(MOUTH - 200 * dx, MOUTH - 200 * dz, sea, 36).to(MOUTH, MOUTH, sea, 36, 10);
            var delta = new DeltaColumns.Builder();
            for (int j = -SIDE; j <= SIDE; j++) {
                for (int i = -10; i <= FRONT + 8; i++) {
                    int kind;
                    if (i <= FRONT) {
                        if (i == 7 + (j & 3) && (j & 1) == 0) continue;
                        kind = j < -20 ? DeltaColumns.LAND : j < 20 ? DeltaColumns.LOWERED : DeltaColumns.RAISED;
                    } else if (j < -48) {
                        continue;
                    } else {
                        kind = Math.abs(j) <= 8 ? DeltaColumns.ARM : j < 32 ? DeltaColumns.OPEN : DeltaColumns.LAND;
                    }
                    delta.put(MOUTH + i * dx - j * dz, MOUTH + i * dz + j * dx,
                        DeltaColumns.encode(kind, i <= FRONT ? 0.5 : -1), 4);
                }
            }
            var vectors = GateFixtures.drawnVectors(form, line).withDeltas(delta.from(MOUTH, MOUTH).build());
            try (var reader = GateFixtures.readerWith(form, vectors)) {
                boolean[][] sand = new boolean[2 * SIDE + 3][FRONT + 2];
                int span = 0, patches = 0, deepest = 0, widest = 0;
                for (int j = -SIDE; j <= SIDE; j++) {
                    int depth = 0;
                    for (int i = -10; i <= FRONT; i++) {
                        int x = MOUTH + i * dx - j * dz, z = MOUTH + i * dz + j * dx;
                        if (vectors.deltas.at(x, z) == 0) continue;
                        int zone = RiverCoast.zone(reader, x, z);
                        short reach = RiverCoast.reach((short) (RiverDeposit.SWAMP | RiverDeposit.LOW), zone, false);
                        if (!RiverCoast.beach(reach)) continue;
                        assertTrue(i > FRONT - 4 && j >= -48 && Math.abs(j) > 8, x + "," + z);
                        sand[j + SIDE + 1][i] = true;
                        depth++;
                    }
                    if (depth > 0 && span == 0) patches++;
                    span = depth == 0 ? 0 : span + 1;
                    deepest = Math.max(deepest, depth);
                    widest = Math.max(widest, span);
                }
                assertTrue(patches >= 4 && deepest >= 3 && widest <= 8);
                for (int row = 1; row <= 2 * SIDE + 1; row++) {
                    for (int i = FRONT - 3; i <= FRONT; i++) {
                        if (sand[row][i]) assertTrue(square(sand, row, i), row + "," + i);
                    }
                }
            }
        }
    }

    /** How far the front of a lobe stands out, with a bay between 40 and 64 whose shores see little of the sea. */
    private static int lobe(int j) {
        double front = 60 * Math.sqrt(1 - Math.pow(j / 130.0, 2));
        return (int) Math.round(j >= 40 && j <= 64 ? front - 34 : front);
    }

    @Test
    void wavesHeapAFewUnlikeRidgesWhereTheFrontIsOpen() {
        var form = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "softWaters", "1");
        double sea = form.header.seaLevel;
        var line = new GateFixtures.Drawn().at(MOUTH - 200, MOUTH, sea, 36).to(MOUTH, MOUTH, sea, 36, 10);
        var delta = new DeltaColumns.Builder();
        for (int j = -120; j <= 120; j++) {
            for (int i = -10; i <= 90; i++) {
                boolean land = i <= lobe(j);
                delta.put(MOUTH + i, MOUTH + j, DeltaColumns.encode(land ? DeltaColumns.LAND : DeltaColumns.OPEN, land ? 0.5 : -2), 0);
            }
        }
        var vectors = GateFixtures.drawnVectors(form, line).withDeltas(delta.from(MOUTH, MOUTH).build());
        var lengths = new java.util.ArrayList<Integer>();
        try (var reader = GateFixtures.readerWith(form, vectors); var again = GateFixtures.readerWith(form, vectors)) {
            var square = new RiverCoast.Square();
            int run = 0;
            for (int j = -120; j <= 121; j++) {
                int depth = 0;
                for (int i = -10; j <= 120 && i <= lobe(j); i++) {
                    int zone = RiverCoast.zone(reader, MOUTH + i, MOUTH + j);
                    if (!RiverCoast.beach(RiverCoast.reach((short) 0, zone, false))) continue;
                    assertTrue(j < 38 || j > 66, "sand in the bay at " + i + "/" + j);
                    assertTrue(lobe(j) >= 40, "sand far behind the front at " + i + "/" + j);
                    depth++;
                }
                assertTrue(depth <= 4);
                if (depth > 0) run++;
                else if (run > 0) {
                    lengths.add(run);
                    run = 0;
                }
            }
            // The other way round and square by square, as a tile asks.
            for (int j = 120; j >= -120; j--) for (int i = 90; i >= -10; i--) {
                assertEquals(RiverCoast.zone(reader, MOUTH + i, MOUTH + j), RiverCoast.zone(again, MOUTH + i, MOUTH + j, true, square), i + "/" + j);
            }
        }
        assertTrue(lengths.size() == 2 || lengths.size() == 3, "ridges " + lengths);
        lengths.sort(null);
        for (int k = 1; k < lengths.size(); k++) assertTrue(lengths.get(k) >= 1.3 * lengths.get(k - 1), "ridges " + lengths);
        assertTrue(lengths.getLast() >= 16, "ridges " + lengths);
    }

    private static boolean square(boolean[][] sand, int row, int i) {
        for (int j = row - 1; j <= row; j++) {
            for (int k = i - 1; k <= i; k++) {
                if (sand[j][k] && sand[j + 1][k] && sand[j][k + 1] && sand[j + 1][k + 1]) return true;
            }
        }
        return false;
    }
}
