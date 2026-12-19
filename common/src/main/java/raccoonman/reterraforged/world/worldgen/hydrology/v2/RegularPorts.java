package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMaterialRouting.locked;

/** Project disjoint regular sources against one unchanged material forest, in snapshot order. */
final class RegularPorts {
    private static final int MISS = 0, EXACT = 33;
    private final RegularFlow snapshot;
    private final RowParallel workers;
    private final int[] offsets, history;
    private final int bands;

    private RegularPorts(RegularFlow snapshot, RowParallel workers, int[] offsets, int[] history) {
        this.snapshot = snapshot;
        this.workers = workers;
        this.offsets = offsets;
        this.history = history;
        bands = Math.min(offsets.length, Math.ceilDiv(snapshot.portCount, 128));
    }

    /**
     * After rebuild, outletAreas has been reduced. The low two bytes of linkHistory hold
     * the divide masks and the previous signed direction. Refuse the loan if another
     * phase still uses the high bits, or if two ports might compete for one source.
     * The ordinary material selector handles every refused loan.
     */
    static RegularPorts borrow(AdaptiveDrainage.Snapshot adaptive, ErosionState state, FlowRouting flow,
                               RowParallel workers, int[] outletAreas, int[] linkHistory) {
        if (!state.regularEvolution || !(adaptive instanceof RegularFlow f) || f.portCount == 0
            || f.portCount > linkHistory.length || flow.chunkCount == 0
            || flow.chunkStart[flow.chunkCount] != flow.stackSize
            || state.epochOriginX != (int) state.epochOriginX || state.epochOriginZ != (int) state.epochOriginZ
            || state.lattice.spacing <= 0 || state.lattice.spacing != (int) state.lattice.spacing) return null;
        SolveControl control = RegularDrainage.coverageControl(f);
        int previous = -1;
        for (int i = 0; i < f.portCount; i++) {
            if ((i & 4095) == 0) control.check();
            if (linkHistory[i] != (short) linkHistory[i] || f.portNodes[i] <= previous) return null;
            previous = f.portNodes[i];
        }
        return new RegularPorts(f, workers, outletAreas, linkHistory);
    }

    private int start(int band) {
        return (int) ((long) snapshot.portCount * band / bands);
    }

    int select(AdaptiveMaterialRouting out, Source source, ErosionState state, FlowRouting flow,
               float[] spill, int[] protectedExit, SolveControl control) {
        var poll = new RegularPoll(control);
        // A routing chunk contains whole outlet trees. Preserve downstream-first order within it.
        control.check();
        workers.forTasks(flow.chunkCount, chunk -> {
            for (int at = flow.chunkStart[chunk], end = flow.chunkStart[chunk + 1]; at < end; at++) {
                if ((at & 4095) == 0) poll.check();
                int node = flow.stack[at];
                protectedExit[node] = locked(state, node) ? node : protectedExit[flow.receiver[node]];
            }
        });

        try {
            // Each source occurs once. Its half-open rectangle owns all eligible donors.
            workers.forTasks(bands, b -> {
                int count = 0;
                boolean deferred = false;
                for (int i = start(b), end = start(b + 1); i < end; i++) {
                    if ((i & 1023) == 0) poll.check();
                    int choice = choose(snapshot.portNodes[i], state, flow, spill, protectedExit);
                    store(i, choice);
                    if (choice == EXACT) deferred = true;
                    else if (choice != MISS) count++;
                }
                offsets[b] = deferred ? ~count : count;
            });

            // Only the coordinator calls the source's exact ownership oracle or the page lease.
            int rows = 0;
            for (int b = 0; b < bands; b++) {
                int used = offsets[b];
                offsets[b] = rows;
                rows += used < 0 ? ~used : used;
                for (int i = start(b), end = start(b + 1); i < end; i++) {
                    control.check();
                    if (used >= 0 || (history[i] >>> 16) != EXACT) continue;
                    var port = snapshot.ports().get(i);
                    var link = out.find(snapshot, source, port, state, flow, spill, protectedExit);
                    if (link == null) {
                        store(i, MISS);
                        continue;
                    }
                    // find() considers the four floor/ceil donors around a crossing.
                    var c = port.crossing();
                    int dx = link.donor() % state.lattice.width - floor(c.fromX(), state.epochOriginX, state.lattice.spacing);
                    int dz = link.donor() / state.lattice.width - floor(c.fromZ(), state.epochOriginZ, state.lattice.spacing);
                    store(i, 1 + (dz << 4) + (dx << 3) + link.direction());
                    rows++;
                }
            }
            if (rows != 0) {
                out.reserveRegularRows(rows);
                int total = rows;
                workers.forTasks(bands, b -> pack(out, state, b, total, poll));
                control.check();
                out.publishRegularRows(rows);
            }
            return snapshot.portCount - rows;
        } finally {
            // Restore the exact signed previous direction before relabelling or rollback.
            for (int i = 0; i < snapshot.portCount; i++) history[i] = (short) history[i];
        }
    }

    private void store(int index, int choice) {
        history[index] = (history[index] & 0xffff) | (choice << 16);
    }

    private static int floor(int coordinate, double origin, double spacing) {
        return (int) Math.floor((coordinate - origin) / spacing);
    }

    private void pack(AdaptiveMaterialRouting out, ErosionState state, int band, int total, RegularPoll poll) {
        var grid = state.lattice;
        int row = offsets[band];
        for (int i = start(band), end = start(band + 1); i < end; i++) {
            if ((i & 1023) == 0) poll.check();
            int code = (history[i] >>> 16) - 1;
            if (code < 0) continue;
            var port = snapshot.ports().get(i);
            var c = port.crossing();
            int col = floor(c.fromX(), state.epochOriginX, grid.spacing) + ((code >>> 3) & 1);
            int z = floor(c.fromZ(), state.epochOriginZ, grid.spacing) + (code >>> 4);
            int dir = code & 7, donor = z * grid.width + col;
            double wx = state.epochOriginX + col * grid.spacing, wz = state.epochOriginZ + z * grid.spacing;
            double rx = wx + Lattice.DX[dir] * grid.spacing, rz = wz + Lattice.DZ[dir] * grid.spacing;
            double distance = squared(wx - c.fromX(), wz - c.fromZ()) + squared(rx - c.toX(), rz - c.toZ());
            out.packRegularRow(row++, port, donor, donor + grid.offset[dir], dir, distance);
        }
        if (row != (band + 1 == bands ? total : offsets[band + 1]))
            throw new IllegalStateException("inconsistent material port prefix");
    }

    private int choose(int from, ErosionState state, FlowRouting flow, float[] spill, int[] protectedExit) {
        int dest = snapshot.recv[from];
        if (!snapshot.owned(from) || !snapshot.owned(dest)) return MISS;
        Bounds a = snapshot.mesh.box(from), b = snapshot.mesh.box(dest);
        if (snapshot.mesh.land(from) != a.area() || snapshot.mesh.land(dest) != b.area()) return EXACT;
        var c = snapshot.cross(from);
        var grid = state.lattice;
        double x = (c.fromX() - state.epochOriginX) / grid.spacing;
        double z = (c.fromZ() - state.epochOriginZ) / grid.spacing;
        if (x != (int) x || z != (int) z) return EXACT;
        if (x < 1 || x >= grid.width - 1 || z < 1 || z >= grid.height - 1
            || !a.contains(c.fromX(), c.fromZ())) return MISS;

        // The floor/ceil window of an aligned crossing has exactly one donor.
        int donor = (int) z * grid.width + (int) x, former = flow.receiver[donor];
        if (locked(state, donor) || former < 0 || locked(state, former)) return MISS;
        Bounds target = b;
        int best = -1, selected = -1;
        double distance = Double.POSITIVE_INFINITY;
        for (int dir = 0; dir < grid.offset.length; dir++) {
            int dx = Lattice.DX[dir], dz = Lattice.DZ[dir];
            double rx = c.fromX() + dx * grid.spacing, rz = c.fromZ() + dz * grid.spacing;
            if (rx < target.x0() || rx >= target.x1() || rz < target.z0() || rz >= target.z1()) continue;
            int receiver = donor + grid.offset[dir];
            if (locked(state, receiver) || protectedExit[receiver] != protectedExit[former]
                || !(spill[receiver] < spill[donor]) || !(state.z[receiver] < state.z[donor])
                || !insideUnion(a, target, c.fromX(), c.fromZ(), dx, dz)) continue;
            double d = squared(rx - c.toX(), rz - c.toZ());
            if (best < 0 || d < distance || d == distance && receiver < best) {
                best = receiver;
                selected = dir;
                distance = d;
            }
        }
        return selected + 1;
    }

    private static double squared(double x, double z) { return x * x + z * z; }

    // For fully owned rectangles the first integer D8 site outside a must be in b.
    // The endpoint is in b, so convexity certifies the rest, including diagonal sites.
    private static boolean insideUnion(Bounds a, Bounds b, int x, int z, int dx, int dz) {
        long kx = dx > 0 ? (long) a.x1() - x : dx < 0 ? (long) x - a.x0() + 1 : Long.MAX_VALUE;
        long kz = dz > 0 ? (long) a.z1() - z : dz < 0 ? (long) z - a.z0() + 1 : Long.MAX_VALUE;
        long k = Math.min(kx, kz);
        return b.contains((int) (x + k * dx), (int) (z + k * dz));
    }
}
