package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * The bay in which a lake meets the first point of its outlet, or the last point of a river that ends in it. The solve often puts that
 * point on a single node at the tip of an arm one node wide, and an average over the nodes leaves such an arm out. The bay goes from
 * the point along the nodes of the lake to its open water and widens from the river to a step of the lattice.
 */
final class LakeMouth {
    /** Nodes of the lake among a node and its eight neighbours from which on it lies in open water. A straight shore has six. */
    private static final int OPEN = 6;
    /** Steps of the lattice after which a bay ends in the arm, if that is longer. */
    private static final int STEPS = 6;
    private static final int PIECES = 4;
    /** Blocks over which the bay and the shore round into each other. */
    static final double ROUND = 6;
    // A river wider than this keeps its own water on the lake's level around the point, and the lake stays clear of its drop.
    private static final double TIP = 6;

    /** The vertex of the river. */
    final int point;
    /** Index of the lake. */
    final int lake;
    private final double[] x, z, half;
    private final double towardX, towardZ;

    private LakeMouth(int point, int lake, double[] x, double[] z, double[] half) {
        this.point = point;
        this.lake = lake;
        this.x = x;
        this.z = z;
        this.half = half;
        double dx = x[1] - x[0], dz = z[1] - z[0], length = Math.sqrt(dx * dx + dz * dz);
        towardX = dx / length;
        towardZ = dz / length;
    }

    /** The mouth at a vertex, or null where no lake of its level lies there or the lake has no other node beside it. */
    static LakeMouth at(FluvialReader r, int point, boolean head) {
        var v = r.v;
        double inv = r.invSpacing, spacing = r.h.spacing;
        int i = (int) Math.floor((v.x[point] - r.h.originX) * inv + 0.5), j = (int) Math.floor((v.z[point] - r.h.originZ) * inv + 0.5);
        int id = node(r, i, j);
        if (id == 0 || v.lakeLevel[id - 1] != v.water[point]) return null;
        int s = r.streamOf(point), step = head ? 1 : -1, next = point + step;
        while (next > v.start[s] && next < v.start[s + 1] - 1 && v.x[next] == v.x[point] && v.z[next] == v.z[point]) next += step;
        double dx = (double) v.x[point] - v.x[next], dz = (double) v.z[point] - v.z[next], span = Math.sqrt(dx * dx + dz * dz);
        if (span > 0) {
            dx /= span;
            dz /= span;
        }

        double most = STEPS * spacing;
        double[] a = new double[STEPS + 2], b = new double[STEPS + 2];
        int[] seen = new int[STEPS + 1];
        a[0] = v.x[point];
        b[0] = v.z[point];
        int n = 0;
        double length = 0;
        do {
            seen[n] = j * r.h.width + i;
            double best = 0;
            int bestI = 0, bestJ = 0;
            for (int m = -1; m <= 1; m++) {
                for (int k = -1; k <= 1; k++) {
                    int p = i + k, q = j + m;
                    if (node(r, p, q) != id || seen(seen, n, q * r.h.width + p)) continue;
                    double toX = r.h.originX + p * spacing - a[n], toZ = r.h.originZ + q * spacing - b[n];
                    // The way with the most water. Among equals straight along the lattice, then on from the river.
                    double worth = 4 * around(r, p, q, id) + (k == 0 || m == 0 ? 1 : 0) + 0.4 * (dx * toX + dz * toZ) * inv;
                    if (worth <= best) continue;
                    best = worth;
                    bestI = p;
                    bestJ = q;
                }
            }
            if (best == 0) break;
            double toX = r.h.originX + bestI * spacing, toZ = r.h.originZ + bestJ * spacing;
            double run = Math.sqrt((toX - a[n]) * (toX - a[n]) + (toZ - b[n]) * (toZ - b[n]));
            if (n > 0 && length + run > most) break;
            length += run;
            i = bestI;
            j = bestJ;
            n++;
            a[n] = toX;
            b[n] = toZ;
        } while (n < STEPS && around(r, i, j, id) < OPEN);
        if (n == 0) return null;
        if (n == 1) {
            // Leave the river in its own direction.
            double toX = a[1] - a[0], toZ = b[1] - b[0], along = dx * toX + dz * toZ;
            a[2] = a[1];
            b[2] = b[1];
            a[1] = a[0] + (along > 0 ? 0.5 * length * dx : 0.5 * toX);
            b[1] = b[0] + (along > 0 ? 0.5 * length * dz : 0.5 * toZ);
            n = 2;
        }
        double from = Math.min(RiverSection.halfWidth(v.width[point], r.rp.minHalfWidth), spacing);
        return bend(point, id - 1, a, b, n, from, Math.max(from, 0.5 * spacing));
    }

    /** Six steps, the widest bay, its rounding into the shore and the hollow beyond that shore. */
    static double reach(FluvialReader r) {
        return (STEPS + 1) * r.h.spacing + ROUND + LakeOutline.most(r);
    }

    // In the extra band test the actual end and the nearest column of the square before fetching any lake nodes.
    static boolean reaches(FluvialReader r, int point, int left, int top) {
        double spacing = r.h.spacing;
        double half = Math.clamp(RiverSection.halfWidth(r.v.width[point], r.rp.minHalfWidth), 0.5 * spacing, spacing);
        double limit = STEPS * spacing + half + ROUND + LakeOutline.most(r);
        double x = r.v.x[point], z = r.v.z[point];
        double dx = x - Math.clamp(x, left, left + 31), dz = z - Math.clamp(z, top, top + 31);
        return dx * dx + dz * dz < limit * limit;
    }

    /** A mouth can walk on through any neck short of open water, including diagonal links between full squares. */
    static boolean arm(FluvialReader r, int left, int top) {
        double inv = r.invSpacing, pad = 3 * r.h.spacing;
        int ax = (int) Math.floor((left - pad - r.h.originX) * inv), bx = (int) Math.ceil((left + 31 + pad - r.h.originX) * inv);
        int az = (int) Math.floor((top - pad - r.h.originZ) * inv), bz = (int) Math.ceil((top + 31 + pad - r.h.originZ) * inv);
        for (int j = az; j <= bz; j++) {
            for (int i = ax; i <= bx; i++) {
                int id = node(r, i, j);
                if (id != 0 && around(r, i, j, id) < OPEN) return true;
            }
        }
        return false;
    }

    // One curve through the middles of the steps, so that no corner of the lattice is left.
    private static LakeMouth bend(int point, int lake, double[] a, double[] b, int n, double from, double to) {
        int curves = n - 1, count = curves * PIECES + 1;
        double[] x = new double[count], z = new double[count], half = new double[count];
        for (int k = 0; k < count; k++) {
            int c = Math.min(k / PIECES, curves - 1);
            double t = (k - c * PIECES) / (double) PIECES;
            x[k] = curve(a, c, curves, t);
            z[k] = curve(b, c, curves, t);
            half[k] = from + (to - from) * Planform.smooth(k / (count - 1.0));
        }
        return new LakeMouth(point, lake, x, z, half);
    }

    private static double curve(double[] a, int c, int curves, double t) {
        double from = c == 0 ? a[0] : (a[c] + a[c + 1]) / 2, to = c == curves - 1 ? a[c + 2] : (a[c + 1] + a[c + 2]) / 2;
        double u = 1 - t;
        return u * u * from + 2 * u * t * a[c + 1] + t * t * to;
    }

    private static boolean seen(int[] seen, int n, int node) {
        for (int k = 0; k <= n; k++) if (seen[k] == node) return true;
        return false;
    }

    private static int around(FluvialReader r, int i, int j, int id) {
        // The centre is a known lake node. Its tile's apron holds all eight neighbours.
        var lake = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE).lake;
        int centre = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
        int count = 0;
        for (int row = centre - StoredForm.EDGE; row <= centre + StoredForm.EDGE; row += StoredForm.EDGE) {
            for (int k = row - 1; k <= row + 1; k++) if (lake[k] == id) count++;
        }
        return count;
    }

    /** Number of the lake at a node of the lattice, one more than its index, or 0. */
    static int node(FluvialReader r, int i, int j) {
        if (i < 0 || j < 0 || i >= r.h.width || j >= r.h.height) return 0;
        var t = r.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
        if (t == null || t.lake == null) return 0;
        return t.lake[(j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO];
    }

    /** Whether a place lies so near to the point that the river's own first or last drop may stand beside it. */
    boolean tip(double px, double pz) {
        double dx = px - x[0], dz = pz - z[0];
        return dx * dx + dz * dz <= TIP * TIP;
    }

    /** Blocks beyond the edge of the bay, negative within it. The river keeps what lies on its own side of the point. */
    double gap(double px, double pz) {
        double gap = Double.POSITIVE_INFINITY;
        for (int k = 0; k + 1 < x.length; k++) {
            double ex = x[k + 1] - x[k], ez = z[k + 1] - z[k], dx = px - x[k], dz = pz - z[k];
            double t = ColumnComposer.projectionT(dx, dz, ex, ez, ex * ex + ez * ez);
            dx -= t * ex;
            dz -= t * ez;
            gap = Math.min(gap, Math.sqrt(dx * dx + dz * dz) - half[k] - t * (half[k + 1] - half[k]));
        }
        return Math.max(gap, -(px - x[0]) * towardX - (pz - z[0]) * towardZ);
    }
}
