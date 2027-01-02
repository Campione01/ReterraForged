package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.Locale;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.CreekBranches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;

/** Floodplain relief and its outlets, on the final river lines before either view of the ground is packed. */
public final class RiverLevees {
    // Both lake and tarn guides stop after 256 blocks in the rill planner.
    private static final double SPILL_REACH = 256;
    static final String PART = "river-levees";
    final HydrologyInput in;
    final ErosionState state;
    final FlowRouting flow;
    final ChannelNetwork net;
    final boolean quick;
    final LeveePatch patch;
    final LeveeMarks marks;
    final BitSet crest;
    final LeveeLength lengths;
    LeveeGaps gaps;
    private final int[] start;
    private final int[] wet;
    private double length;
    private int openings, mouths, heads, spills, oldArms;
    private int best, bestNode, bestRiver;

    RiverLevees(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net, boolean quick, boolean banks) {
        this.in = in;
        this.state = state;
        this.flow = flow;
        this.net = net;
        this.quick = quick;
        patch = new LeveePatch(state, flow, in.control);
        marks = banks ? new LeveeMarks(state.lattice.size, quick) : null;
        start = new int[net.streams.size() + 1];
        for (int k = 0; k < net.streams.size(); k++) {
            var s = net.streams.get(k);
            double blocks = 0;
            for (int q = 1; q <= s.mouthVertex; q++) blocks += Math.hypot(s.x[q] - s.x[q - 1], s.z[q] - s.z[q - 1]);
            length += blocks;
            start[k + 1] = start[k] + 1 + (int) (blocks / in.spacing);
        }
        crest = new BitSet(start[net.streams.size()]);
        lengths = new LeveeLength(start[net.streams.size()]);
        wet = new int[start[net.streams.size()]];
    }

    /** Quick's separate surface already contains the lake beds and the unchanged exterior. */
    public static void quick(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net, float[] surface) {
        try (var rows = new RowParallel(1)) {
            quick(in, state, flow, net, surface, rows);
        }
    }

    public static void quick(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net, float[] surface, RowParallel rows) {
        finish(in, state, flow, net, surface, null, rows);
        // Pools need an explicit empty swamp mask. Quick can skip packing the shore after that.
        var marks = state.levees;
        if (marks != null && marks.wet.isEmpty() && marks.low.isEmpty() && marks.high.isEmpty()) release(state, in.control);
    }

    static BeltPlaning.Report full(HydrologyInput in, ErosionSolver.Result solved, ChannelNetwork net) {
        try (var rows = in.threadFactory instanceof RowParallel.BatchFactory
                ? new RowParallel(in.erosion.threads, in.threadFactory, in.control) : new RowParallel(1)) {
            return finish(in, solved.state, solved.routing, net, null, solved.upliftTouched, rows);
        }
    }

    private static BeltPlaning.Report finish(HydrologyInput in, ErosionState state, FlowRouting flow,
                                             ChannelNetwork net, float[] surface, boolean[] touched, RowParallel rows) {
        var belt = RiverPieces.BENDS.on() ? new BeltPlaning.Report() : null;
        boolean banks = RiverPieces.LEVEES.on();
        // Springs define the head widths. Only ponds depend on the new swamp marks.
        RiverPools.apply(in, state, net, true, () -> lay(in, state, flow, net, surface, belt, touched, banks, rows));
        if (belt != null && RiverPieces.TYPES.on()) CourseBranches.lay(in, state, net);
        PublicationProgress.report(in.control, PublicationProgress.Step.LEVEES, 1, 1);
        return belt;
    }

    static void lay(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net, float[] surface,
                    BeltPlaning.Report belt, boolean[] touched, boolean banks) {
        try (var rows = new RowParallel(1)) {
            lay(in, state, flow, net, surface, belt, touched, banks, rows);
        }
    }

    private static void lay(HydrologyInput in, ErosionState state, FlowRouting flow, ChannelNetwork net, float[] surface,
                            BeltPlaning.Report belt, boolean[] touched, boolean banks, RowParallel rows) {
        int largest = 0;
        long cells = net.streams.size();
        for (var stream : net.streams) {
            largest = Math.max(largest, stream.x.length);
            for (int i = 1; i <= stream.mouthVertex; i++) {
                cells += (long) Math.ceil(Math.hypot(stream.x[i] - stream.x[i - 1], stream.z[i] - stream.z[i - 1]) / in.spacing);
            }
        }
        boolean metrics = banks && Boolean.getBoolean("rtf.fluvial.memoryMetrics");
        long scratch = (metrics ? 16384L : 4096L) + 8L * net.streams.size() + 7L * cells + 80L * largest;
        boolean split = (banks || belt != null && state.epochWriteMask != null) && LeveeDry.needed(net);
        if (split) for (var s : net.streams) scratch += 96L + 8L * Math.ceilDiv(s.x.length, Long.SIZE);
        long live = banks ? LeveeMarks.bytes(state.lattice.size, surface != null) : 0;
        var lease = in.control.riverLease();
        lease.reserveRequired(PART, scratch + live);
        RiverLevees run = null;
        try {
            run = new RiverLevees(in, state, flow, net, surface != null, banks);
            if (metrics) run.profile("before");
            long startCpu = EvolutionMetrics.threadCpu();
            if (belt != null) BeltPlaning.swept(state, flow, net, in, run.patch, rows);
            long cpu = EvolutionMetrics.threadCpu();
            PublicationProgress.report(in.control, PublicationProgress.Step.LEVEES, 1, 3);
            var dry = split ? LeveeDry.segments(in, state, net) : null;
            if (banks) LeveeTiles.draw(run, dry, rows);
            PublicationProgress.report(in.control, PublicationProgress.Step.LEVEES, 2, 3);
            if (banks) run.patch.connect(run);
            if (metrics) run.gaps = net.leveeGaps = run.patch.crossings();
            run.gaps(banks ? dry : null);
            run.patch.drain(run, surface, belt, touched);
            if (belt != null) PlainHollows.mark(in, state, net, dry);
            if (banks) {
                lease.allocated(PART, live);
                live = 0;
                state.levees = run.marks;
                if (metrics) {
                    run.report(belt, cpu, startCpu, scratch + run.patch.reserved);
                    run.profile("after");
                }
            }
        } finally {
            lease.releaseReserved(PART, scratch + live + (run == null ? 0 : run.patch.reserved));
        }
    }

    static void release(ErosionState state, SolveControl control) {
        if (state.levees != null) {
            control.riverLease().retire(PART, state.levees.bytes);
            state.levees = null;
        }
    }

    /** Transfer the Quick marks into the existing second flags plane. */
    public static byte[] details(HydrologyInput in, ErosionState state, byte[] flags, byte[] details) {
        if (state.levees == null) return details;
        byte[] result = state.levees.details(flags, details);
        release(state, in.control);
        return result;
    }

    int interval(int river, double along) {
        return Math.min(start[river + 1] - 1, start[river] + (int) (along / in.spacing));
    }

    void wet(int key, int river, int interval) {
        marks.wet.set(key);
        int n = ++wet[interval];
        if (n > best) {
            best = n;
            bestNode = key;
            bestRiver = river;
        }
    }

    int node(double x, double z) {
        int col = (int) Math.round((x - in.originX) / in.spacing);
        int row = (int) Math.round((z - in.originZ) / in.spacing);
        return col <= 0 || row <= 0 || col >= in.width - 1 || row >= in.height - 1 ? -1 : row * in.width + col;
    }

    boolean land(int key) {
        return key >= 0 && in.owned[key] != 0 && in.nodeKind[key] == HydrologyInput.LAND
            && (state.flags[key] & (NodeFlags.FIXED | NodeFlags.LAKE_OUTLET)) == 0 && state.lakeId.get(key) < 0
            && (state.fans == null || !state.fans.raised(key)) && (state.gorges == null || state.gorges.index(key) < 0);
    }

    boolean room(int key) {
        if (!BeltPlaning.movable(state, key)) return false;
        if (net.terraces != null && net.terraces.levels != null && net.terraces.levels[key] != 0) return false;
        return StoredForm.keepsFloor(NodeFlags.FLOODPLAIN, state.lattice, n -> in.nodeKind[n] == HydrologyInput.OCEAN, key);
    }

    private void gaps(BitSet[] dry) {
        patch.beginGaps();
        for (int k = 0; k < net.streams.size(); k++) {
            in.control.check();
            var s = net.streams.get(k);
            boolean crossed = false;
            for (int q = 1; q <= s.mouthVertex; q++) {
                double radius = Math.max(8, Math.max(s.width[q - 1], s.width[q]));
                boolean gorge = s.kinds != null && s.kinds.gorgeAt(s.param[q]);
                double bank = 0.5 * Math.min(s.width[q - 1], s.width[q]);
                boolean empty = dry != null && dry[k] != null && dry[k].get(q - 1);
                crossed |= gap(gorge || empty ? -1 : k, s.x[q - 1], s.z[q - 1], s.x[q], s.z[q], radius, radius - bank,
                    empty ? Double.NEGATIVE_INFINITY : s.water[q - 1], s.water[q]);
            }
            if (crossed) {
                openings++;
                if (s.receivingStream >= 0 || s.forkStation >= 0) mouths++;
            }
            if (s.nodes.length != 0 && s.forkStation < 0 && net.reaches.get(s.reaches[0]).fromLake < 0 && creek(s)) heads++;
        }
        for (var arm : net.relicts) {
            boolean hit = false;
            for (int q = 1; q < arm.x.length; q++) {
                hit |= gap(-1, arm.x[q - 1], arm.z[q - 1], arm.x[q], arm.z[q],
                    8 + 0.5 * Math.max(arm.width[q - 1], arm.width[q]), 8, arm.level, arm.level);
            }
            if (hit) oldArms++;
        }
        for (int lake = 0; lake < state.lakeCount; lake++) {
            int i = state.lakeOutlet[lake];
            boolean crossed = false;
            for (double length = 0; i >= 0 && state.active(i) && length <= SPILL_REACH;) {
                int j = flow.receiver[i];
                crossed |= link(i, j < 0 ? i : j);
                if (net.nodeOrder[i] != 0 || j < 0 || state.lakeId.get(j) >= 0) break;
                length += in.spacing * Math.hypot(i % in.width - j % in.width, i / in.width - j / in.width);
                i = j;
            }
            if (crossed) spills++;
        }
    }

    // Rill fitting comes after the pack. Its possible mouths are already fixed to the heads of the drawn rivers.
    private boolean creek(Stream s) {
        int i = s.nodes[0];
        boolean hit = gap(-1, s.x[0], s.z[0], in.originX + (i % in.width) * in.spacing,
            in.originZ + (i / in.width) * in.spacing, 8);
        for (int step : state.lattice.offset) {
            int j = i + step;
            if (flow.receiver[j] == i && net.nodeOrder[j] == 0 && state.active(j)) {
                hit |= upstream(j, i, CreekBranches.REACH);
            }
        }
        return hit;
    }

    private boolean upstream(int i, int to, double remaining) {
        boolean gap = link(i, to);
        remaining -= in.spacing * Math.hypot(i % in.width - to % in.width, i / in.width - to / in.width);
        if (remaining > 0) for (int step : state.lattice.offset) {
            int j = i + step;
            if (flow.receiver[j] == i && net.nodeOrder[j] == 0 && state.active(j) && state.lakeId.get(j) < 0) {
                gap |= upstream(j, i, remaining);
            }
        }
        return gap;
    }

    private boolean link(int a, int b) {
        return gap(-1, in.originX + a % in.width * in.spacing, in.originZ + a / in.width * in.spacing,
            in.originX + b % in.width * in.spacing, in.originZ + b / in.width * in.spacing, Math.max(8, in.spacing));
    }

    private boolean gap(int river, double x, double z, double endX, double endZ, double radius) {
        return gap(river, x, z, endX, endZ, radius, 0, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY);
    }

    private boolean gap(int river, double x, double z, double endX, double endZ, double radius, double margin,
                        double startWater, double endWater) {
        double step = in.spacing, dx = endX - x, dz = endZ - z, span = dx * dx + dz * dz;
        x -= in.originX;
        z -= in.originZ;
        double reach = radius + 4 * step;
        int a = Math.max(1, (int) Math.ceil((x + Math.min(0, dx) - reach) / step));
        int b = Math.min(in.width - 2, (int) Math.floor((x + Math.max(0, dx) + reach) / step));
        int c = Math.max(1, (int) Math.ceil((z + Math.min(0, dz) - reach) / step));
        int d = Math.min(in.height - 2, (int) Math.floor((z + Math.max(0, dz) + reach) / step));
        boolean hit = false;
        for (int row = c; row <= d; row++) {
            int base = row * in.width, end = base + b + 1;
            double v = row * step - z;
            for (int key = patch.next(base + a, end); key < end; key = patch.next(key + 1, end)) {
                int col = key - base;
                double u = col * step - x;
                double t = span == 0 ? 0 : Math.clamp((u * dx + v * dz) / span, 0, 1);
                double distance = Math.hypot(u - dx * t, v - dz * t) - radius;
                if (distance >= 4 * step && distance + margin > state.lattice.distance[1]) continue;
                double adjacent = distance + margin <= state.lattice.distance[1] && Double.isFinite(startWater)
                    ? startWater + t * (endWater - startWater) : Double.NEGATIVE_INFINITY;
                int i = patch.at(key);
                if (gaps != null && river >= 0 && distance <= 0 && patch.foreignCrest(i, river)
                    && net.streams.get(river).receivingStream >= 0) gaps.tributary(key);
                hit |= patch.gap(i, river, distance, margin, adjacent, in, col, row);
            }
        }
        return hit;
    }

    // Isolate the active lines from the raster key, wetland pools and epoch facts in the vectors file.
    private void profile(String phase) {
        String digest = PreparationFingerprints.digest("river-lines", out -> {
            out.writeInt(net.streams.size());
            for (Stream s : net.streams) {
                out.writeInt(s.receivingStream);
                out.writeInt(s.joinStation);
                out.writeInt(s.endNode);
                out.writeInt(s.nodes.length);
                for (int i : s.nodes) {
                    out.writeInt(i);
                    out.writeInt(flow.receiver[i]);
                }
                out.writeInt(s.x.length);
                for (int i = 0; i < s.x.length; i++) {
                    out.writeLong(Double.doubleToRawLongBits(s.x[i]));
                    out.writeLong(Double.doubleToRawLongBits(s.z[i]));
                    out.writeLong(Double.doubleToRawLongBits(s.width[i]));
                    out.writeLong(Double.doubleToRawLongBits(s.water[i]));
                    out.writeLong(Double.doubleToRawLongBits(s.bed[i]));
                }
            }
        });
        System.err.println("RTF_LEVEE_LINES phase=" + phase + " count=" + net.streams.size() + " sha256=" + digest);
    }

    private void report(BeltPlaning.Report belt, long cpu, long begin, long bytes) {
        double built = crest.cardinality() * in.spacing;
        lengths.report(in.spacing);
        System.err.printf(Locale.ROOT, "RTF_LEVEES rivers=%.3f leveeKm=%.3f share=%.4f gaps=%d mouths=%d heads=%d spills=%d old=%d "
            + "wet=%d linked=%d low=%d high=%d most=%d,%d river=%d cpuMs=%.3f beltMs=%.3f swept=%d scratch=%d retained=%d%n",
            length / 1000, built / 1000, built / Math.max(1, length), openings, mouths, heads, spills, oldArms,
            marks.wet.cardinality(), patch.linked, quick ? marks.low.cardinality() : 0, quick ? marks.high.cardinality() : 0,
            Math.round(in.originX + bestNode % in.width * in.spacing), Math.round(in.originZ + bestNode / in.width * in.spacing),
            bestRiver, (EvolutionMetrics.threadCpu() - cpu) / 1e6, (cpu - begin) / 1e6, belt == null ? 0 : belt.lowered,
            bytes, marks.bytes);
    }
}
