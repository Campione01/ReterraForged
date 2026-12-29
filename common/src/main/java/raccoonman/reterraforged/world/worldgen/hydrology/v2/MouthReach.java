package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/** The receiving shore can lie beside the last chord, or close again beyond a short extension. */
final class MouthReach {
    private static final int STEPS = 18, RADIUS = STEPS / 6, EXTENT = STEPS + RADIUS;
    private static final int SIDE = 2 * EXTENT + 1;
    private MouthReach() {}

    static BitSet ocean(ErosionState state) {
        return DeltaMouths.openSea(state.mouthKinds, state.lattice.width, state.lattice.height);
    }

    static boolean open(ErosionState state, BitSet ocean, double x, double z, double width) {
        return open(state.lattice.width, state.lattice.height, state.lattice.spacing, state.z0, state.seaLevel,
            ocean, x, z, width);
    }

    static boolean open(HydrologyInput in, BitSet ocean, double x, double z, double width) {
        return open(in.width, in.height, in.spacing, in.baseElevation, in.seaLevel,
            ocean, x - in.originX, z - in.originZ, width);
    }

    private static boolean open(int stride, int rows, double spacing, float[] raw, double level,
                                BitSet ocean, double x, double z, double width) {
        var wet = new boolean[SIDE * SIDE];
        double step = width / (STEPS * spacing);
        int lip = 4 * STEPS / 9;
        for (int j = -EXTENT; j <= EXTENT; j++) {
            for (int i = -EXTENT; i <= EXTENT; i++) {
                // The rear of a rolling disk can rest on the river itself as it passes the lip.
                if (i * i + j * j <= lip * lip) {
                    wet[SIDE * SIDE / 2 + j * SIDE + i] = true;
                    continue;
                }
                double px = x / spacing + i * step, pz = z / spacing + j * step;
                if (px < 0 || pz < 0 || px >= stride - 1 || pz >= rows - 1) continue;
                if (!ocean.get((int) Math.round(pz) * stride + (int) Math.round(px))) continue;
                int a = (int) pz * stride + (int) px;
                double fx = px - (int) px, fz = pz - (int) pz;
                wet[SIDE * SIDE / 2 + j * SIDE + i] = (1 - fz) * ((1 - fx) * raw[a] + fx * raw[a + 1])
                    + fz * ((1 - fx) * raw[a + stride] + fx * raw[a + stride + 1]) <= level;
            }
        }
        // Roll a third-width disk from inside the flared cap to one width out, including round a headland.
        var seen = new boolean[wet.length];
        int[] queue = new int[wet.length];
        int tail = 0;
        for (int j = -lip; j <= lip; j++) {
            for (int i = -lip; i <= lip; i++) {
                if (i * i + j * j > lip * lip) continue;
                int at = SIDE * SIDE / 2 + j * SIDE + i;
                seen[at] = true;
                if (fits(wet, at)) queue[tail++] = at;
            }
        }
        for (int k = 0; k < tail; k++) {
            int at = queue[k], i = at % SIDE - EXTENT, j = at / SIDE - EXTENT;
            if (i * i + j * j >= STEPS * STEPS) return true;
            for (int d = 0; d < 8; d += 2) {
                int next = at + Lattice.DZ[d] * SIDE + Lattice.DX[d];
                if (seen[next]) continue;
                seen[next] = true;
                if (fits(wet, next)) queue[tail++] = next;
            }
        }
        return false;
    }

    private static boolean fits(boolean[] wet, int at) {
        for (int j = -RADIUS; j <= RADIUS; j++) {
            for (int i = -RADIUS; i <= RADIUS; i++) {
                if (i * i + j * j <= RADIUS * RADIUS && !wet[at + j * SIDE + i]) return false;
            }
        }
        return true;
    }
}
