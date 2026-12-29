package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.PriorityQueue;

/** A low passage from a bare river end to the adjoining sea. The original river stays in place. */
final class MouthCut {
    private static final int PER_WIDTH = 6, RANGE = 3 * PER_WIDTH, RADIUS = RANGE + PER_WIDTH / 2;
    private static final int SIDE = 2 * RADIUS + 1, SIZE = SIDE * SIDE, CENTRE = SIZE / 2;
    private static final double SHORE = -3, SEA = -2, RIVER = -1, BLOCKED = Double.POSITIVE_INFINITY;
    private final HydrologyInput in;
    private final FluvialReader reader;
    private final DeltaMouths mouths;
    private final BitSet ocean;
    private final Q4PlacementGate.RillIndex kept;
    private final DeltaColumns.Builder existing;
    private final BlockSample sample = new BlockSample();
    private final int stream, x, z;
    private final double width, pitch;
    private final double[] ground = new double[SIZE], cost = new double[SIZE], distance = new double[SIZE];
    private final int[] previous = new int[SIZE];
    private final boolean[] settled = new boolean[SIZE];

    MouthCut(HydrologyInput in, FluvialReader reader, DeltaMouths mouths, Q4PlacementGate.RillIndex kept,
             DeltaColumns.Builder existing, int stream, double width, BitSet ocean) {
        this.in = in;
        this.reader = reader;
        this.mouths = mouths;
        this.ocean = ocean;
        this.kept = kept;
        this.existing = existing;
        this.stream = stream;
        this.width = width;
        this.pitch = width / PER_WIDTH;
        int end = reader.v.start[stream + 1] - 1;
        x = Math.round(reader.v.x[end]);
        z = Math.round(reader.v.z[end]);
    }

    static long bytes(double width) {
        long side = (long) Math.ceil(7 * width / DeltaColumns.CELL) + 2;
        // At most one improvement per step length (axial or diagonal), each with a queue slot.
        return (128L << 10) + 10 * AdaptiveLeaves.arrayBytes(8L * SIZE) + 2L * SIZE * 40
            + side * side * (AdaptiveLeaves.arrayBytes(2L * DeltaColumns.COLUMNS) + 96);
    }

    boolean lay() {
        for (int i = 0; i < SIZE; i++) {
            int dx = i % SIDE - RADIUS, dz = i / SIDE - RADIUS;
            ground[i] = dx * dx + dz * dz > RADIUS * RADIUS ? BLOCKED
                : read(x + (int) Math.round(dx * pitch), z + (int) Math.round(dz * pitch));
        }
        if (ground[CENTRE] != RIVER || !openSea()) return false;
        int end = route();
        if (end < 0) return false;
        int length = 1;
        for (int at = end; at != CENTRE; at = previous[at]) {
            length++;
        }
        double[] px = new double[length], pz = new double[length];
        for (int i = length - 1, at = end; i >= 0; i--, at = previous[at]) {
            px[i] = (at % SIDE - RADIUS) * pitch;
            pz[i] = (at / SIDE - RADIUS) * pitch;
        }
        double[] sx = px.clone(), sz = pz.clone();
        smooth(sx);
        smooth(sz);
        double[] bx = sx.clone(), bz = sz.clone();
        double lengthX = px[length - 1], lengthZ = pz[length - 1];
        double turn = Math.copySign(1, MouthPlan.drift(x, z, in.network.seed));
        for (int i = 1; i < length - 1; i++) {
            double bow = turn * 0.08 * Math.sin(Math.PI * i / (length - 1));
            bx[i] -= lengthZ * bow;
            bz[i] += lengthX * bow;
        }
        // Rounding can cross a protected column that the surveyed path skirted.
        return cut(bx, bz) || cut(sx, sz) || cut(px, pz);
    }

    private double read(int bx, int bz) {
        int col = (int) Math.floor((bx - in.originX) / in.spacing + 0.5);
        int row = (int) Math.floor((bz - in.originZ) / in.spacing + 0.5);
        if (col < 0 || col >= in.width || row < 0 || row >= in.height
                || existing.cell(bx, bz) != null || kept.touches(bx, bz)) return BLOCKED;
        int node = row * in.width + col;
        boolean offshore = in.owned[node] == 0;
        if (offshore && (in.nodeKind[node] != HydrologyInput.OCEAN && in.nodeKind[node] != HydrologyInput.UNOWNED_LAND
                || !mouths.owns(node))) return BLOCKED;
        double base = placement(bx, bz, offshore);
        if (!Double.isFinite(base)) return BLOCKED;
        if (!sample.owned) {
            if (base < in.seaLevel) return water(node);
            if (in.nodeKind[node] != HydrologyInput.OCEAN) return BLOCKED;
            return low(base);
        }
        if (sample.lake >= 0 || sample.relict >= 0 || sample.entrenched >= 0 || sample.cliffBand
                || sample.stream >= 0 && sample.stream != stream || DeltaColumns.higherWaterBlock(sample.water, in.seaLevel)) {
            return BLOCKED;
        }
        if (Double.isFinite(sample.water)) {
            if (sample.landform == BlockSample.SEA) return water(node);
            return sample.landform == BlockSample.CHANNEL && sample.stream == stream ? RIVER : BLOCKED;
        }
        return low(sample.height);
    }

    private double placement(int bx, int bz, boolean offshore) {
        double base;
        if (in.blockBase == null) base = MouthPlan.base(in, bx, bz);
        else if (offshore && in.blockBase.source() instanceof RiverDeltas.SeaFloor sea) base = sea.seaHeight(bx, bz);
        else base = in.blockBase.source().height(bx, bz);
        return Double.isFinite(base) ? reader.sampleForPlacement(bx, bz, base, sample) : base;
    }

    // Tidal pools cost no excavation, but cannot establish an outlet.
    private double water(int node) {
        return ocean.get(node) ? SEA : SHORE;
    }

    private double low(double height) {
        return height <= in.seaLevel + 3 ? Math.max(0, height - in.seaLevel) : BLOCKED;
    }

    // Only sea connected to the outer ring on both grids counts toward the goal disk.
    private boolean openSea() {
        int tail = 0;
        for (int i = 0; i < SIZE; i++) {
            int dx = i % SIDE - RADIUS, dz = i / SIDE - RADIUS;
            if (ground[i] == SEA && dx * dx + dz * dz > (RADIUS - 1) * (RADIUS - 1)) {
                settled[i] = true;
                previous[tail++] = i;
            }
        }
        if (tail == 0) return false;
        for (int i = 0; i < tail; i++) {
            int at = previous[i];
            for (int d = 0; d < 8; d += 2) {
                int next = at + Lattice.DZ[d] * SIDE + Lattice.DX[d];
                if (next < 0 || next >= SIZE || Math.abs(next % SIDE - at % SIDE) > 1) continue;
                if (ground[next] == SEA && !settled[next]) {
                    settled[next] = true;
                    previous[tail++] = next;
                }
            }
        }
        for (int i = 0; i < SIZE; i++) if (ground[i] == SEA && !settled[i]) ground[i] = SHORE;
        Arrays.fill(settled, false);
        return true;
    }

    // A width of open sea must fit at the far end, beyond the sand rather than in a thin tidal slit.
    private boolean sea(int at) {
        int r = PER_WIDTH / 2;
        for (int j = -r; j <= r; j++) for (int i = -r; i <= r; i++) {
            if (i * i + j * j <= r * r && ground[at + j * SIDE + i] != SEA) return false;
        }
        return true;
    }

    private int route() {
        Arrays.fill(cost, BLOCKED);
        Arrays.fill(distance, BLOCKED);
        for (int at = 0; at < SIZE; at++) {
            int x = at % SIDE - RADIUS, z = at / SIDE - RADIUS;
            if (x * x + z * z > RANGE * RANGE) continue;
            double rise = 0;
            for (int j = -1; j <= 1; j++) for (int i = -1; i <= 1; i++) {
                double h = ground[at + j * SIDE + i];
                if (h >= 0) rise += 1 + h * h;
            }
            cost[at] = 1 + rise / 3;
        }
        distance[CENTRE] = 0;
        // Keep the scan's row-major tie order and double costs.
        record Step(int cell, double cost) {}
        var queue = new PriorityQueue<>(Comparator.comparingDouble(Step::cost).thenComparingInt(Step::cell));
        queue.add(new Step(CENTRE, 0));
        while (!queue.isEmpty()) {
            int at = queue.remove().cell();
            if (settled[at]) continue;
            if (sea(at)) return at;
            settled[at] = true;
            for (int d = 0; d < 8; d++) {
                int next = at + Lattice.DZ[d] * SIDE + Lattice.DX[d];
                double through = distance[at] + cost[next] * ((d & 1) == 0 ? 1 : Math.sqrt(2));
                if (through < distance[next]) {
                    previous[next] = at;
                    distance[next] = through;
                    queue.add(new Step(next, through));
                }
            }
        }
        return -1;
    }

    private static void smooth(double[] line) {
        for (int pass = 0; pass < 3; pass++) {
            double last = line[0];
            for (int i = 1; i < line.length - 1; i++) {
                double here = line[i];
                line[i] = 0.25 * (last + 2 * here + line[i + 1]);
                last = here;
            }
        }
    }

    private boolean cut(double[] px, double[] pz) {
        var made = new DeltaColumns.Builder();
        double core = width / 6 + 1, edge = core + 0.09 * width;
        int last = px.length - 1;
        double radius = width / 2;
        int left = 0, right = 0, top = 0, bottom = 0;
        for (int k = 0; k < px.length; k++) {
            double reach = k == last ? Math.max(edge, radius) : edge;
            left = Math.min(left, (int) Math.floor(px[k] - reach));
            right = Math.max(right, (int) Math.ceil(px[k] + reach));
            top = Math.min(top, (int) Math.floor(pz[k] - reach));
            bottom = Math.max(bottom, (int) Math.ceil(pz[k] + reach));
        }
        // The same eight neighbours as MouthPlan.Window. Only three rows are live in this scan.
        byte[][] banks = new byte[3][right - left + 3];
        for (int j = top; j <= bottom; j++) {
            in.control.check();
            byte[] first = banks[0];
            banks[0] = banks[1];
            banks[1] = banks[2];
            banks[2] = first;
            Arrays.fill(first, (byte) 0);
            for (int i = left; i <= right; i++) {
                double d = edge;
                for (int k = 1; k < px.length; k++) {
                    d = Math.min(d, ShoreCurve.distance(i, j, px[k - 1], pz[k - 1], px[k], pz[k]));
                }
                // Clear low spits between the survey samples across the whole receiving disk.
                double dx = i - px[last], dz = j - pz[last];
                double goal = dx * dx + dz * dz;
                boolean inside = goal <= radius * radius;
                if (d >= edge && !inside) continue;
                int bx = x + i, bz = z + j;
                double wave = ShoreCurve.noise(in.network.seed, bx, bz, width * 0.55);
                double half = core + (edge - core) * (0.5 + 0.5 * wave);
                if (d > half && !inside) continue;
                double ground = read(bx, bz);
                if (ground == BLOCKED || ground >= 0 && besideHigherWater(bx, bz, banks, i - left + 1)) {
                    if (inside || d <= core) return false;
                    continue;
                }
                if (ground < 0) continue;
                double fraction = d * d / (half * half);
                if (inside) fraction = Math.min(fraction, goal / (radius * radius));
                double depth = 0.7 + Math.min(5, width * 0.08) * (1 - fraction);
                made.put(bx, bz, DeltaColumns.encode(DeltaColumns.ARM, -depth), 2 * half);
            }
        }
        if (made.isEmpty()) return false;
        existing.lay(made.from(x, z));
        return true;
    }

    boolean besideHigherWater(int bx, int bz, byte[][] banks, int at) {
        for (int dz = -1; dz <= 1; dz++) {
            byte[] row = banks[dz + 1];
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) continue;
                if (row[at + dx] == 0) {
                    int col = (int) Math.floor((bx + dx - in.originX) / in.spacing + 0.5);
                    int line = (int) Math.floor((bz + dz - in.originZ) / in.spacing + 0.5);
                    if (col < 0 || col >= in.width || line < 0 || line >= in.height) continue;
                    if (!Double.isFinite(placement(bx + dx, bz + dz, in.owned[line * in.width + col] == 0))) continue;
                    row[at + dx] = (byte) (sample.water > in.seaLevel + DeltaColumns.RIVER_ABOVE_SEA ? 2 : 1);
                }
                if (row[at + dx] == 2) return true;
            }
        }
        return false;
    }
}
