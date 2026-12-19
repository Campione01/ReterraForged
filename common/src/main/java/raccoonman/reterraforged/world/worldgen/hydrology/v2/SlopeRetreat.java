package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

/**
 * Extend read support across oblique stream contacts and unstable fades.
 * The only output is a pair of masks. Neither heights nor sediment are edited.
 */
final class SlopeRetreat {
    private final ErosionState state;
    private final EpochWriteMask writes;
    private final EpochDrainage topology;
    private final float[] delta;
    private final int width;
    private final int height;
    private final double spacing;
    private final int stride;
    private final double[] corrections;
    private final double[] weights;
    private final int[] nearest;
    private final double[] offsetX;
    private final double[] offsetZ;
    private final double[] wx = new double[4];
    private final double[] wz = new double[4];
    private final BitSet additions;

    private SlopeRetreat(ErosionState state, EpochDrainage topology, float[] delta) {
        this.state = state;
        this.topology = topology;
        writes = state.epochWriteMask;
        additions = writes.transitionScratch();
        this.delta = delta;
        width = state.lattice.width;
        height = state.lattice.height;
        spacing = state.lattice.spacing;
        // A control cell plus one column on each side for half-cell ties and diagonals.
        stride = (int) Math.ceil(spacing) + 2;
        corrections = new double[stride * stride];
        weights = new double[corrections.length];
        nearest = new int[corrections.length];
        offsetX = new double[stride];
        offsetZ = new double[stride];
    }

    private static boolean dry(ErosionState state, int i) {
        return state.active(i) && (state.epochOwned == null || state.epochOwned[i] != 0)
            && state.lakeId[i] < 0 && (state.flags[i] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED)) == 0;
    }

    private static boolean available(ErosionState state, int i) {
        return dry(state, i) && (state.floorRecord == null || state.floorRecord.step(i) == 0);
    }

    private static boolean supported(ErosionState state, int i) {
        return state.epochLandAllowed(i) || state.epochWriteMask.containsProposed(i);
    }

    private static boolean shoulder(ErosionState state, int donor, int side) {
        return supported(state, side) || available(state, side) && state.sameEpochBasin(donor, side);
    }

    /** Replay the incision threshold against its exact inputs, including the already lowered receiver. */
    static void passage(ErosionState state, FlowRouting flow, ErosionParameters p, float[] entering, SolveControl control) {
        passage(state, flow, p, entering, control, flow.stack, flow.stackSize);
    }

    static void passage(ErosionState state, FlowRouting flow, ErosionParameters p, float[] entering, SolveControl control,
                        int[] sites, int count) {
        passage(state, flow, p, entering, control, sites, count, null);
    }

    static void passage(ErosionState state, FlowRouting flow, ErosionParameters p, float[] entering, SolveControl control,
                        int[] sites, int count, StreamPowerIncision.Geology geology) {
        var profile = geology == null ? null : new StreamPowerIncision.Profile();
        EpochWriteMask mask = state.epochWriteMask;
        int width = state.lattice.width;
        for (int at = 0; at < count; at++) {
            if ((at & 0xffff) == 0) control.check();
            int i = sites[at];
            if (!state.epochLandAllowed(i) || !(state.lastDrop[i] > 0) || flow.area[i] < p.channelHeadArea) continue;
            int r = flow.receiver[i];
            if (r < 0 || state.lakeId[r] >= 0 || !state.active(r) || !state.sameEpochBasin(i, r)) continue;
            int dx = r % width - i % width;
            if (dx == 0 || r / width == i / width) continue;
            int a = i + dx, b = r - dx;
            if (supported(state, a) && supported(state, b)) continue;
            // lastDrop also includes slope failure. Recover the entering
            // material before either process, keeping the accepted receiver.
            double k = state.kRock[i];
            if (profile != null) {
                profile.load(geology, state, i);
                profile.at((double) state.z0[i] - entering[i]);
                k *= profile.factor;
            }
            double threshold = StreamPowerIncision.Profile.threshold(p, k);
            double floor = state.z[r] + threshold * state.lattice.distance[flow.direction[i]] / Math.sqrt(flow.area[i]);
            if (!(entering[i] > floor) || !shoulder(state, i, a) || !shoulder(state, i, b)) continue;
            if (!supported(state, a)) mask.admitRetreat(a, EpochWriteMask.Retreat.PASSAGE);
            if (!supported(state, b)) mask.admitRetreat(b, EpochWriteMask.Retreat.PASSAGE);
        }
    }

    /** Compute the least closure of the simultaneous fade requests on the final drainage. */
    static void transition(ErosionState state, EpochDrainage topology, float[] scratch, SolveControl control) {
        SlopeRetreat surface = new SlopeRetreat(state, topology, scratch);
        for (int i = 0; i < scratch.length; i++) {
            if ((i & 0xffff) == 0) control.check();
            double dz = state.active(i) ? state.groundAt(i) - state.z0[i] : 0;
            scratch[i] = (float) (StoredForm.quantize(dz, StoredForm.DZ_QUANTUM) * StoredForm.DZ_QUANTUM);
        }
        surface.finish(control, DryBankCut.MODE == DryBankCut.SECTION);
    }

    private void finish(SolveControl control, boolean reserve) {
        if (reserve) reserveShoulders(control);
        close(control);
    }

    // Authorise the dry continuation, not more channel incision. This uses
    // only the committed drainage and unmodified, reachable bank material.
    static void reserveShoulders(ErosionState state, EpochDrainage topology, SolveControl control) {
        new SlopeRetreat(state, topology, null).reserveShoulders(control);
    }

    private void reserveShoulders(SolveControl control) {
        var channels = state.placedChannelParameters;
        var read = state.epochRead;
        if (channels == null || read == null) return;
        long start = StreamPowerIncision.Geology.cpu();
        additions.clear();
        int sources = 0;
        for (int at = 0; at < topology.orderedCount(); at++) {
            if ((at & 0x3fff) == 0) control.check();
            int i = topology.downstreamFirst(at);
            double area = topology.weightedArea(i);
            if (area < channels.areaChannel || !dry(state, i) || !writes.supportsRead(i)) continue;
            double w = channels.baseWidth(area);
            double half = Math.max(read.minHalfWidth, w * 0.5);
            double extent = read.sideReach + Math.max(read.minBankBlocks, w * read.bankBlendWidths);
            double foot = state.z[i];
            double along = 0;
            int p = i;
            long basin = topology.basinKey(i);
            while (along < w) {
                int q = topology.receiver(p);
                if (q < 0 || !dry(state, q) || topology.basinKey(q) != basin) break;
                double step = spacing * Math.hypot(p % width - q % width, p / width - q / width);
                if (step <= 0) break;
                double fraction = Math.min(1, (w - along) / step);
                foot = Math.min(foot, state.z[p] + fraction * (state.z[q] - state.z[p]));
                along += step;
                p = q;
            }
            sources++;
            int span = (int) Math.ceil((half + extent) / spacing + 0.5);
            int x = i % width, z = i / width;
            for (int dz = -span; dz <= span; dz++) {
                int row = z + dz;
                if (row <= 0 || row >= height - 1) continue;
                for (int dx = -span; dx <= span; dx++) {
                    if (x + dx <= 0 || x + dx >= width - 1) continue;
                    int j = i + dz * width + dx;
                    if (writes.supportsRead(j) || additions.get(j) || !available(state, j)
                        || state.z0[j] != state.z[j] || topology.basinKey(j) != basin) continue;
                    double relief = state.z0[j] - foot;
                    if (relief <= 0) continue;
                    double radius = half + Math.min(extent, relief / 3.0 + 0.5) + 0.5 * spacing;
                    if ((dx * dx + dz * dz) * spacing * spacing > radius * radius) continue;
                    if (connected(i, dx, dz, basin)) additions.set(j);
                }
            }
        }
        int granted = additions.cardinality();
        for (int j = additions.nextSetBit(0); j >= 0; j = additions.nextSetBit(j + 1))
            writes.admitRetreat(j, EpochWriteMask.Retreat.TRANSITION);
        additions.clear();
        if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
            System.err.println("RTF_SHOULDERS sources=" + sources + " granted=" + granted
                + " cpuNs=" + (start < 0 ? -1 : StreamPowerIncision.Geology.cpu() - start));
        }
    }

    private boolean unprotected(int j, long basin) {
        return dry(state, j) && topology.basinKey(j) == basin
            && (state.minElevation == null || !Float.isFinite(state.minElevation[j]))
            && (state.corridor == null || state.corridor[j] == 0);
    }

    private boolean connected(int i, int dx, int dz, long basin) {
        int n = Math.max(Math.abs(dx), Math.abs(dz)), p = i;
        for (int k = 1; k <= n; k++) {
            int q = i + (int) Math.round(k * (double) dx / n) + width * (int) Math.round(k * (double) dz / n);
            int stepX = q % width - p % width;
            if (!unprotected(q, basin)) return false;
            if (stepX != 0 && q / width != p / width
                && (!unprotected(p + stepX, basin) || !unprotected(q - stepX, basin))) return false;
            double rise = (double) state.z0[q] - state.z0[p];
            double length = p / width != q / width && stepX != 0 ? spacing * Math.sqrt(2) : spacing;
            if (Math.abs(rise) > StreamPowerIncision.Geology.HARD_SLOPE * length
                || rise < 0 && state.z0[p] > state.z0[i]) return false;
            p = q;
        }
        return true;
    }

    private void close(SolveControl control) {
        do {
            additions.clear();
            for (int i = 0; i < delta.length; i++) {
                if ((i & 1023) == 0) control.check();
                if (!state.active(i)) continue;
                boolean inside = writes.supportsRead(i);
                for (int offset : state.lattice.offset) {
                    if (inside != writes.supportsRead(i + offset)) {
                        scan(i % width, i / width);
                        break;
                    }
                }
            }
            // Only committed support is visible during a sweep. Index order is the canonical node order.
            for (int i = additions.nextSetBit(0); i >= 0; i = additions.nextSetBit(i + 1)) {
                writes.admitRetreat(i, EpochWriteMask.Retreat.TRANSITION);
            }
        } while (!additions.isEmpty());
    }

    private void scan(int col, int row) {
        double x = state.epochOriginX + col * spacing;
        double z = state.epochOriginZ + row * spacing;
        double x0 = Math.ceil(x - spacing * 0.5), z0 = Math.ceil(z - spacing * 0.5);
        int nx = (int) (Math.ceil(x + spacing * 0.5) - x0);
        int nz = (int) (Math.ceil(z + spacing * 0.5) - z0);
        for (int k = -1; k <= nx; k++) {
            double u = (x0 + k - x) / spacing;
            offsetX[k + 1] = u - Math.floor(u + 0.5);
        }
        for (int j = -1; j <= nz; j++) {
            double v = (z0 + j - z) / spacing;
            offsetZ[j + 1] = v - Math.floor(v + 0.5);
            int iz = row + (int) Math.floor(v);
            CubicBSpline.weights(v - Math.floor(v), wz);
            for (int k = -1; k <= nx; k++) {
                int slot = (j + 1) * stride + k + 1;
                double u = (x0 + k - x) / spacing;
                int ix = col + (int) Math.floor(u);
                int a = (int) Math.floor(u + 0.5), b = (int) Math.floor(v + 0.5);
                int node = (row + b) * width + col + a;
                nearest[slot] = node;
                weights[slot] = weight(node, u - a, v - b);
                CubicBSpline.weights(u - Math.floor(u), wx);
                corrections[slot] = spline(ix, iz);
            }
        }
        for (int j = 0; j < nz; j++) {
            for (int k = 0; k < nx; k++) {
                int a = (j + 1) * stride + k + 1;
                pair(a, a + 1, true);
                pair(a, a + stride, true);
                pair(a, a + stride + 1, false);
                pair(a, a + stride - 1, false);
            }
        }
    }

    // Match the zero apron of the packed correction field.
    private double spline(int x, int z) {
        double sum = 0;
        for (int j = 0; j < 4; j++) {
            int row = z + j - 1;
            if (row < 0 || row >= height) continue;
            double line = 0;
            for (int k = 0; k < 4; k++) {
                int col = x + k - 1;
                if (col >= 0 && col < width) line += wx[k] * delta[row * width + col];
            }
            sum += wz[j] * line;
        }
        return sum;
    }

    private double weight(int node, double x, double z) {
        if (!writes.supportsRead(node) || !state.active(node)) return 0;
        int dx = x < 0 ? -1 : 1, dz = z < 0 ? -width : width;
        double a = 2 * Math.abs(x), b = 2 * Math.abs(z);
        double w = writes.supportsRead(node + dx) ? 1 : 1 - a;
        if (!writes.supportsRead(node + dz)) w = Math.min(w, 1 - b);
        if (!writes.supportsRead(node + dx + dz)) w = Math.min(w, 1 - a * b);
        return w;
    }

    private void pair(int a, int b, boolean axial) {
        double wa = weights[a], wb = weights[b];
        if (wa == wb && (wa == 1 || wa == 0)) return;
        int i = nearest[a], j = nearest[b];
        if (!dry(state, i) || !dry(state, j)) return;
        double ca = corrections[a], cb = corrections[b];
        double limit = Math.min(state.criticalSlope[i], state.criticalSlope[j]);
        double scale = axial ? 1 : 1 / Math.sqrt(2);
        double grade = Math.abs(wa * ca - wb * cb) * scale;
        double fade = Math.abs((ca + cb) * 0.5 * (wa - wb)) * scale;
        if (Math.max(grade, fade) <= limit) return;
        request(i, a, wa);
        request(j, b, wb);
    }

    private void request(int i, int slot, double fade) {
        if (fade == 1 || !writes.supportsRead(i)) return;
        double x = offsetX[slot % stride], z = offsetZ[slot / stride];
        int dx = x < 0 ? -1 : 1, dz = z < 0 ? -width : width;
        double a = 2 * Math.abs(x), b = 2 * Math.abs(z);
        if (1 - a == fade) offer(i, i + dx);
        if (1 - b == fade) offer(i, i + dz);
        if (1 - a * b == fade) offer(i, i + dx + dz);
    }

    private void offer(int i, int j) {
        if (writes.supportsRead(j) || !available(state, j) || state.z[j] != state.z0[j]) return;
        long basin = topology.basinKey(i);
        if (basin >= 0 && topology.basinKey(j) == basin) additions.set(j);
    }
}
