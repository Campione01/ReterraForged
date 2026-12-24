package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.concurrent.atomic.AtomicBoolean;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Source;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMaterialRouting.locked;

/** Project disjoint regular sources against one unchanged material forest, in snapshot order. */
final class RegularPorts {
    private static final int MISS = 0, EXACT = 33;
    // A port at a mixed leaf costs up to a tenth of a millisecond, and they lie side by side along the coast.
    private static final int SURVEY_PORTS = 64;
    private final RegularFlow snapshot;
    private final RowParallel workers;
    private final int[] offsets, choices;
    private final int bands;

    private RegularPorts(RegularFlow snapshot, RowParallel workers, int[] offsets) {
        this.snapshot = snapshot;
        this.workers = workers;
        this.offsets = offsets;
        choices = snapshot.grid.hint;
        bands = Math.min(offsets.length, Math.ceilDiv(snapshot.portCount, 128));
    }

    /**
     * After rebuild, outletAreas has been reduced. The choice of every port goes into the hints of the snapshot's faces, which
     * have done their work with its last flood: the next solve binds them again. Refuse the loan if there are too few of them
     * or if two ports might compete for one source. The ordinary material selector handles every refused loan.
     */
    static RegularPorts borrow(AdaptiveDrainage.Snapshot adaptive, ErosionState state, FlowRouting flow,
                               RowParallel workers, int[] outletAreas) {
        if (!state.regularEvolution || !(adaptive instanceof RegularFlow f) || f.portCount == 0
            || f.portCount > f.grid.hint.length || flow.chunkCount == 0
            || flow.chunkStart[flow.chunkCount] != flow.stackSize
            || state.epochOriginX != (int) state.epochOriginX || state.epochOriginZ != (int) state.epochOriginZ
            || state.lattice.spacing <= 0 || state.lattice.spacing != (int) state.lattice.spacing) return null;
        var ports = new RegularPorts(f, workers, outletAreas);
        SolveControl control = RegularDrainage.coverageControl(f);
        control.check();
        var poll = new RegularPoll(control);
        var refused = new AtomicBoolean();
        workers.forTasks(ports.bands, b -> {
            poll.check();
            int from = ports.start(b), previous = from == 0 ? -1 : f.portNodes[from - 1];
            for (int i = from, end = ports.start(b + 1); i < end; i++) {
                if (f.portNodes[i] <= previous) {
                    refused.set(true);
                    return;
                }
                previous = f.portNodes[i];
            }
        });
        return refused.get() ? null : ports;
    }

    private int start(int band) {
        return (int) ((long) snapshot.portCount * band / bands);
    }

    int select(AdaptiveMaterialRouting out, Source source, ErosionState state, FlowRouting flow,
               EpochDrainage.Spill spill, int[] protectedExit, SolveControl control) {
        var poll = new RegularPoll(control);
        // A routing chunk contains whole outlet trees. Preserve downstream-first order within it.
        control.check();
        flow.cuts.downstreamFirst(flow, workers, (chunk, from, end) -> {
            for (int at = from; at < end; at++) {
                if ((at & 4095) == 0) poll.check();
                int node = flow.stack[at];
                protectedExit[node] = locked(state, node) ? node : protectedExit[flow.receiver[node]];
            }
        });

        // Each source occurs once. Its half-open rectangle owns all eligible donors.
        workers.forTasks(bands, b -> {
            int count = 0;
            boolean deferred = false;
            for (int i = start(b), end = start(b + 1); i < end; i++) {
                if ((i & 1023) == 0) poll.check();
                int choice = choose(snapshot.portNodes[i], state, flow, spill, protectedExit);
                choices[i] = choice;
                if (choice == EXACT) deferred = true;
                else if (choice != MISS) count++;
            }
            offsets[b] = deferred ? ~count : count;
        });

        boolean own = source == RegularDrainage.coverageDomain(snapshot).source();
        if (own) survey(out, source, state, flow, spill, protectedExit, poll);
        // Only the coordinator calls the source's exact ownership oracle or the page lease.
        var exact = LinkColumns.exact(source, own ? snapshot.data.links : null);
        int rows = 0;
        for (int b = 0; b < bands; b++) {
            int used = offsets[b];
            offsets[b] = rows;
            control.check();
            if (used >= 0) {
                rows += used;
                continue;
            }
            for (int i = start(b), end = start(b + 1); i < end; i++) {
                if (choices[i] == EXACT) {
                    // Only a sample can refuse, so a stop before it still comes first.
                    control.check();
                    choices[i] = link(i, out, exact, state, flow, spill, protectedExit);
                }
                if (choices[i] != MISS) rows++;
            }
        }
        if (rows != 0) {
            out.reserveRegularRows(rows);
            int total = rows;
            workers.forTasks(bands, b -> pack(out, state, b, total, poll));
            control.check();
            out.publishRegularRows(rows, workers);
        }
        return snapshot.portCount - rows;
    }

    /** Workers settle the ports at mixed leaves as far as the probes of the source reach. The others stay EXACT. */
    private void survey(AdaptiveMaterialRouting out, Source source, ErosionState state, FlowRouting flow, EpochDrainage.Spill spill,
                        int[] protectedExit, RegularPoll poll) {
        var probes = snapshot.data.probes;
        if (probes == null || workers.threads() <= 1 || !(source instanceof AdaptiveSamplingRows census)) return;
        int[] mixed = new int[bands];
        int count = 0;
        for (int b = 0; b < bands; b++) if (offsets[b] < 0) mixed[count++] = b;
        if (count == 0) return;
        int parts = Math.ceilDiv(Math.ceilDiv(snapshot.portCount, bands), SURVEY_PORTS);
        var lanes = new LinkColumns[workers.threads()];
        workers.forLanes(lanes.length, count * parts, (lane, task) -> {
            poll.check();
            int b = mixed[task / parts], from = start(b), size = start(b + 1) - from, part = task % parts;
            int end = from + LakeEvolution.edge(size, part + 1, parts);
            for (int i = from + LakeEvolution.edge(size, part, parts); i < end; i++) {
                if (choices[i] != EXACT) continue;
                if (lanes[lane] == null) lanes[lane] = LinkColumns.probing(census, probes, snapshot.data.links);
                int choice = link(i, out, lanes[lane], state, flow, spill, protectedExit);
                if (!lanes[lane].leftOpen()) choices[i] = choice;
            }
        });
    }

    private int link(int index, AdaptiveMaterialRouting out, LinkColumns columns, ErosionState state, FlowRouting flow,
                     EpochDrainage.Spill spill, int[] protectedExit) {
        int from = snapshot.portNodes[index];
        var c = snapshot.cross(from);
        var link = out.find(snapshot.mesh.box(from), snapshot.mesh.box(snapshot.recv[from]), c, columns, state, flow, spill, protectedExit);
        if (link == null) return MISS;
        // find() considers the four floor/ceil donors around a crossing.
        int dx = link.donor() % state.lattice.width - floor(c.fromX(), state.epochOriginX, state.lattice.spacing);
        int dz = link.donor() / state.lattice.width - floor(c.fromZ(), state.epochOriginZ, state.lattice.spacing);
        return 1 + (dz << 4) + (dx << 3) + link.direction();
    }

    private static int floor(int coordinate, double origin, double spacing) {
        return (int) Math.floor((coordinate - origin) / spacing);
    }

    private void pack(AdaptiveMaterialRouting out, ErosionState state, int band, int total, RegularPoll poll) {
        var grid = state.lattice;
        int row = offsets[band];
        for (int i = start(band), end = start(band + 1); i < end; i++) {
            if ((i & 1023) == 0) poll.check();
            int code = choices[i] - 1;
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

    private int choose(int from, ErosionState state, FlowRouting flow, EpochDrainage.Spill spill, int[] protectedExit) {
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
                || !(spill.at(receiver) < spill.at(donor)) || !(state.z[receiver] < state.z[donor])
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
