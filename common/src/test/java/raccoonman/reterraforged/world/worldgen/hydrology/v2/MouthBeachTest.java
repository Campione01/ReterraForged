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

    private static boolean square(boolean[][] sand, int row, int i) {
        for (int j = row - 1; j <= row; j++) {
            for (int k = i - 1; k <= i; k++) {
                if (sand[j][k] && sand[j + 1][k] && sand[j][k + 1] && sand[j + 1][k + 1]) return true;
            }
        }
        return false;
    }
}
