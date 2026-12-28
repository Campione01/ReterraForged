package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Bounds on consecutive chords during a join trial. A returning arm can be far away along the line. */
class CourseChords {
    private static final int GROUPS = 64;
    // Two candidate tails can coexist, each with a receiver and a stored line. Only the coordinator indexes them.
    static final long SCRATCH = 4 * (128 + AdaptiveLeaves.arrayBytes(8L * 8 * GROUPS));

    final double[][] line;
    final int first, last;
    int before;
    double distance, fraction;
    private double[] bounds;
    private int leaves;

    CourseChords(double[][] line, int count, int centre, double blocks) {
        this.line = line;
        int from = 0, to = count - 1;
        if (blocks != Double.POSITIVE_INFINITY) {
            from = to = centre;
            for (int i = 0; i < count; i++) {
                double dx = line[0][i] - line[0][centre], dz = line[1][i] - line[1][centre];
                if (Math.sqrt(dx * dx + dz * dz) > blocks) continue;
                from = Math.min(from, i);
                to = Math.max(to, i);
            }
        }
        first = Math.max(0, from - 1);
        last = Math.min(count - 1, to + 1);
        before = Math.max(first, Math.min(centre, last - 1));
    }

    void index() {
        int n = last - first;
        if (n < 16) return;
        leaves = Math.min(GROUPS, Integer.highestOneBit(n / 8));
        bounds = new double[8 * leaves];
        for (int i = 0; i < leaves; i++) {
            int low = start(i), high = start(i + 1), k = (i + leaves) * 4;
            for (int r = 0; r < 2; r++) {
                double[] p = line[r];
                double min = p[low], max = min;
                for (int q = low; q < high; q++) {
                    // Include the next start and the rounded projection at t = 1.
                    double end = p[q] + (p[q + 1] - p[q]);
                    min = Math.min(min, Math.min(end, p[q + 1]));
                    max = Math.max(max, Math.max(end, p[q + 1]));
                }
                bounds[k + r] = min;
                bounds[k + r + 2] = max;
            }
        }
        for (int k = (leaves - 1) * 4; k > 0; k -= 4) {
            int child = k * 2;
            for (int r = 0; r < 2; r++) {
                bounds[k + r] = Math.min(bounds[child + r], bounds[child + 4 + r]);
                bounds[k + 2 + r] = Math.max(bounds[child + 2 + r], bounds[child + 6 + r]);
            }
        }
    }

    private int start(int leaf) { return first + (int) ((long) leaf * (last - first) / leaves); }

    void nearest(double x, double z) {
        distance = Double.POSITIVE_INFINITY;
        if (first >= last) return;
        int hint = before;
        project(hint, x, z);
        visit(1, x, z, hint);
    }

    boolean within(double x, double z, double radius) {
        int hint = before;
        distance = radius;
        before = Integer.MAX_VALUE;
        boolean hit = visit(1, x, z, -1);
        if (!hit) before = hint;
        return hit;
    }

    private boolean visit(int node, double x, double z, int hint) {
        int from = first, to = last;
        if (bounds != null) {
            int k = node * 4;
            if (bounds[k] - x > distance || x - bounds[k + 2] > distance
                || bounds[k + 1] - z > distance || z - bounds[k + 3] > distance) return false;
            if (node < leaves) {
                // Radius queries start at the mouth and stop at the first hit.
                return visit(node * 2 + 1, x, z, hint) || visit(node * 2, x, z, hint);
            }
            from = start(node - leaves);
            to = start(node - leaves + 1);
        }
        for (int q = to - 1; q >= from; q--) {
            if (q != hint && project(q, x, z) && hint < 0) return true;
        }
        return false;
    }

    private boolean project(int q, double px, double pz) {
        double x = line[0][q], dx = line[0][q + 1] - x;
        if (x - px > distance && x + dx - px > distance || px - x > distance && px - (x + dx) > distance) return false;
        double z = line[1][q], dz = line[1][q + 1] - z;
        if (z - pz > distance && z + dz - pz > distance || pz - z > distance && pz - (z + dz) > distance) return false;
        double squared = dx * dx + dz * dz;
        double t = squared == 0 ? 0 : ChannelNetwork.clamp01(((px - x) * dx + (pz - z) * dz) / squared);
        double u = x + t * dx - px, v = z + t * dz - pz;
        double away = Math.sqrt(u * u + v * v);
        if (away > distance || away == distance && q >= before) return false;
        distance = away;
        before = q;
        fraction = t;
        return true;
    }
}
