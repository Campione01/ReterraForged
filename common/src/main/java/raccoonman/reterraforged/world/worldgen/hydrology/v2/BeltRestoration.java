package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Physical catchment restoration for the gorge. The pre-restoration lattice remains the hydraulic grade. */
final class BeltRestoration {
    static final byte RESTORED = 1;
    static final byte FILLED = 2;
    /** A restored rim may leave a new dry hollow of at most this many blocks to the join's level fill. */
    private static final float OUTLET_DEPTH = 4.0f;
    /** From this measure on a retraction takes all lift from its supports, so the rounds must end. */
    private static final int OUTLET_ROUNDS = 8;
    /** At this measure all lift goes. */
    private static final int OUTLET_BOUND = 64;
    /** Lattice nodes over which the lift returns beside a retracted support, at the least. */
    private static final int OUTLET_TAPER = 4;
    /** What a retracted support lost fades out beside it no faster than this, in blocks per block. */
    private static final double OUTLET_SLOPE = 0.5;
    /** Lattice nodes around a column whose lift goes when its outlet cannot be retracted. */
    private static final int OUTLET_SURROUNDINGS = 16;
    /** After a step of the outlet rounds no dry column stands more than this above both the planed and the first restored ground. */
    private static final float OUTLET_RAISE = 0.25f;
    final byte[] changed;
    final float[] surface;
    int raisedNodes, filledNodes;
    double restored, filled;
    double source, heightChange;
    int outletRounds, outletPanels, outletRoutes, outletsUnresolved, outletColumns, outletsBlocked, retractedNodes;
    /** Those of the retracted nodes that lost all their lift and are planed nodes again. */
    int nodesWithoutLift;
    /**
     * Measures followed by a whole retraction, columns whose surroundings lost all lift, whether all lift
     * went, and the origins the last measure still found (zero unless the stage broke its contract).
     */
    int outletWholeRounds, outletsRemovedFor, outletsLeft;
    /** Columns that the restoration lowered into a hollow below their old spill level, and whose supports lost all lift for it. */
    int outletsReleased;
    boolean outletLiftCleared;
    double largestRetraction;
    /** The most a step of the outlet rounds left a dry column above both the planed ground and the ground restored at first. */
    double largestRaise;
    /** Dry columns that a step of the outlet rounds left further above both, so that their supports lost all lift. */
    int raiseColumns;
    /** The nodes that lost all their lift in the step of the outlet rounds that runs. */
    private final HashSet<Integer> reverted = new HashSet<>();
    private final Map<Integer, Float> beforeRetraction = new HashMap<>();
    /** The share of its first lift each retracted node keeps. */
    private final Map<Integer, Double> kept = new HashMap<>();

    private BeltRestoration(ErosionState st) {
        changed = new byte[st.lattice.size];
        surface = st.finalElevation();
    }

    /** For fixtures: restored ground given node by node. Nodes at or below the eroded ground carry none. */
    static BeltRestoration of(ErosionState st, float[] lifted) {
        var out = new BeltRestoration(st);
        for (int i = 0; i < lifted.length; i++) out.move(i, lifted[i], RESTORED);
        return out;
    }

    /** The stored flags of a node that carries restored ground, from the flags of the planed node. */
    static int flags(int planed, byte kind) {
        int flags = planed & ~(StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.WALL | StoredForm.CHANNEL);
        return kind == FILLED ? flags | StoredForm.FILLED : flags;
    }

    static BeltRestoration apply(HydrologyInput in, ErosionState st, ErosionSolver.Result solved, ChannelNetwork net) {
        EntrenchedPlanform plan = net.entrenched;
        if (plan == null) return null;
        plan.oldRun = null;
        net.planformRun.pinnedVertices = null;
        Lattice grid = st.lattice;
        float[] weight = new float[grid.size];
        for (int k = 0; k < net.streams.size(); k++) {
            int[] nodes = net.streams.get(k).nodes;
            for (int q = 0; q < nodes.length; q++) weight[nodes[q]] = (float) plan.taper(k, q);
        }
        BeltRestoration out = new BeltRestoration(st);
        FlowRouting route = solved.routing;
        for (int at = 0; at < route.stackSize; at++) {
            int i = route.stack[at];
            if (!st.active(i) || !BeltPlaning.movable(st, i)) { weight[i] = 0; continue; }
            if (net.nodeOrder[i] == 0 && route.receiver[i] >= 0) weight[i] = weight[route.receiver[i]];
            if (!(weight[i] > 0f) || out.surface[i] >= st.z0[i] || st.z0[i] < st.seaLevel) continue;
            float now = (float) (out.surface[i] + weight[i] * ((double) st.z0[i] - out.surface[i]));
            out.move(i, now, RESTORED);
        }
        if (out.raisedNodes == 0) return null;
        out.fill(in, st, solved, net, weight);
        if (!Double.isFinite(out.heightChange) || Math.abs(out.source - out.heightChange) > in.erosion.sedimentTolerance * out.source)
            throw new IllegalStateException("Unbalanced gorge restoration ledger");
        // Relict levels read this same final ground. The hydraulic lattice continues to carry the historic channel grade.
        if (net.planformRun != null) {
            for (int i = 0; i < out.changed.length; i++) {
                if (out.changed[i] != 0) net.planformRun.terrain[i] = out.surface[i];
            }
        }
        return out;
    }

    /**
     * Restored ground must not close a hollow deeper than the limit that drained before, nor deepen an
     * old hollow beyond it. The lift is retracted on the supports of the old drainage route, never below
     * the planed height. A retracted support also lowers the ground beside the route, which can leave a
     * new hollow there, so the restored ground is measured again until a measure finds no outlet. Returns
     * the last pack, which shows the ground as it is left.
     */
    StoredForm limitOutlets(StoredForm under, Supplier<StoredForm> packer, HydrologyInput in, ErosionState state,
                            ChannelNetwork network, StageTimer timer, StitchedJoinInputs.Carry carry) {
        var base = in.blockBase;
        StoredForm restored = packer.get();
        var grid = StitchedJoinInputs.grid(under.header, restored.header, base);
        var earlier = new StitchedJoinInputs.ReaderSurface(under);
        var frames = new ArrayList<Long>();
        for (var frame : DrainageFootprint.select(under, restored, base).frames()) frames.add(frame.key());
        // Retraction only removes lift, so the first selection covers every later round.
        boolean[] selected = StitchedJoinInputs.panels(grid, base, frames);
        if (carry != null) carry.rebase(under, grid, base);
        try (var pool = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            var workers = new RegionalSpill.Workers(pool, base.source(), in.control, timer, "beltOutlets");
            // A restored floor can read below the ground it replaces, so the rounds also release sunken columns.
            var rounds = new StitchedRaiseCaps.Rounds(grid, earlier, selected, OUTLET_DEPTH, workers,
                carry == null ? null : carry.cache).releasing();
            var lift = new Outlets(restored, earlier, grid, packer, in, state, network, workers);
            var outcome = rounds.run(lift, OUTLET_ROUNDS, OUTLET_BOUND);
            outletRounds = outcome.rounds();
            outletPanels = outcome.panels();
            outletRoutes = outcome.routes();
            outletsUnresolved = outcome.unresolved();
            outletColumns = outcome.columns();
            outletWholeRounds = outcome.whole();
            outletsRemovedFor = outcome.removedFor();
            outletsReleased = outcome.released();
            outletLiftCleared = outcome.cleared();
            outletsLeft = outcome.left();
            if (outletsLeft != 0) {
                in.control.violation("Belt outlets: " + outletsLeft + " columns stay closed deeper than " + OUTLET_DEPTH
                    + " blocks after all restored ground was taken back (" + outletRounds + " measures)");
            }
            return lift.restored;
        }
    }

    private record BoundedStep(StoredForm form, DrainageFootprint.Selection footprint) {}

    /** The restored lift as the outlet rounds lower it. */
    private final class Outlets implements StitchedRaiseCaps.Lift {
        private StoredForm restored;
        private StitchedJoinInputs.ReaderSurface formed;
        private final StitchedJoinInputs.ReaderSurface earlier;
        private final RegionalSpill.Grid grid;
        private final Supplier<StoredForm> packer;
        private final HydrologyInput in;
        private final ErosionState state;
        private final ChannelNetwork network;
        private final RegionalSpill.Workers workers;
        /** Panels that read differently since the formed surface was last asked for. */
        private final boolean[] since;
        /** The restored ground before the rounds, from which a raise is measured. */
        private final FluvialReader first;

        Outlets(StoredForm restored, StitchedJoinInputs.ReaderSurface earlier, RegionalSpill.Grid grid,
                Supplier<StoredForm> packer, HydrologyInput in, ErosionState state, ChannelNetwork network,
                RegionalSpill.Workers workers) {
            this.restored = restored;
            this.formed = new StitchedJoinInputs.ReaderSurface(restored);
            first = formed.reader.reader();
            this.earlier = earlier;
            this.grid = grid;
            this.packer = packer;
            this.in = in;
            this.state = state;
            this.network = network;
            this.workers = workers;
            since = new boolean[grid.panels()];
        }

        @Override
        public RegionalSpill.Surface formed() {
            Arrays.fill(since, false);
            return formed;
        }

        @Override
        public boolean[] retract(Map<Long, Float> limits, boolean whole) {
            workers.phase("retract");
            return lowered(BeltRestoration.this.retract(limits, whole, earlier, formed, restored, packer, in, state, network));
        }

        @Override
        public boolean[] remove(Collection<Long> columns) {
            workers.phase("retract");
            var h = restored.header;
            double inv = 1.0 / h.spacing;
            var ratio = new HashMap<Integer, Double>();
            for (long column : columns) {
                int ix = (int) Math.floor(((int) column - h.originX) * inv);
                int iz = (int) Math.floor(((int) (column >> 32) - h.originZ) * inv);
                for (int j = Math.max(0, iz - OUTLET_SURROUNDINGS); j <= Math.min(h.height - 1, iz + OUTLET_SURROUNDINGS); j++) {
                    for (int i = Math.max(0, ix - OUTLET_SURROUNDINGS); i <= Math.min(h.width - 1, ix + OUTLET_SURROUNDINGS); i++) {
                        if (changed[j * h.width + i] != 0) ratio.put(j * h.width + i, 0.0);
                    }
                }
            }
            BeltRestoration.this.retract(ratio, state, network);
            return lowered(packer.get());
        }

        @Override
        public boolean[] release(Collection<Long> columns) {
            workers.phase("retract");
            var ratio = new HashMap<Integer, Double>();
            for (long column : columns) capSupport(ratio, restored.header, (int) column, (int) (column >> 32), 0.0);
            BeltRestoration.this.retract(ratio, state, network);
            return lowered(packer.get());
        }

        @Override
        public boolean[] clear() {
            workers.phase("retract");
            BeltRestoration.this.clear(state, network);
            return lowered(packer.get());
        }

        /**
         * Compare each pass with the form at the start of the step. The reader footprint includes supports
         * that still carry partial lift: the floor blend and the sea-level rule can raise those columns too.
         * A guard pass takes all lift from at least one support, so the repeats end.
         */
        private BoundedStep bounded(StoredForm next) {
            var base = in.blockBase;
            var ratio = new HashMap<Integer, Double>();
            var footprint = DrainageFootprint.select(restored, next, base);
            double worst = raised(next, earlier.reader.reader(), first, base, ratio, footprint, in.control);
            while (!ratio.isEmpty()) {
                int count = reverted.size();
                next = null;
                BeltRestoration.this.retract(ratio, state, network);
                if (reverted.size() == count) throw new IllegalStateException("Outlet raise guard did not take a support");
                next = packer.get();
                ratio.clear();
                footprint = DrainageFootprint.select(restored, next, base);
                worst = raised(next, earlier.reader.reader(), first, base, ratio, footprint, in.control);
            }
            reverted.clear();
            largestRaise = Math.max(largestRaise, worst);
            return new BoundedStep(next, footprint);
        }

        /** Every step that takes lift ends here, so every step is bounded. */
        private boolean[] lowered(StoredForm next) {
            return accept(bounded(next));
        }

        private boolean[] accept(BoundedStep step) {
            var stale = new ArrayList<Long>();
            for (var frame : step.footprint.frames()) stale.add(frame.key());
            workers.phase(null);
            restored = step.form;
            formed = new StitchedJoinInputs.ReaderSurface(restored);
            boolean[] panels = StitchedJoinInputs.panels(grid, in.blockBase, stale);
            for (int p = 0; p < panels.length; p++) since[p] |= panels[p];
            return since.clone();
        }
    }

    /**
     * Scales the lift on the supports of every limited column, or takes all of it in a whole retraction,
     * then takes it where a column still stands above its limit.
     */
    private StoredForm retract(Map<Long, Float> limits, boolean whole, StitchedJoinInputs.ReaderSurface earlier,
                               StitchedJoinInputs.ReaderSurface formed, StoredForm restored,
                               Supplier<StoredForm> packer, HydrologyInput in, ErosionState state,
                               ChannelNetwork network) {
        var source = in.blockBase.source();
        var ratio = new HashMap<Integer, Double>();
        var old = new BlockSample();
        var after = new BlockSample();
        for (var limit : limits.entrySet()) {
            int x = (int) (long) limit.getKey(), z = (int) (limit.getKey() >> 32);
            float raw = source.height(x, z);
            earlier.reader.reader().sampleForSpill(x, z, raw, old);
            formed.reader.reader().sampleForSpill(x, z, raw, after);
            if (!old.owned || !after.owned || !Double.isNaN(old.water) || !Double.isNaN(after.water)) continue;
            double gain = after.height - old.height;
            if (!(gain > 0.0)) continue;
            double keep = whole ? 0.0 : Math.min(1.0, Math.max(0.0, (limit.getValue() - old.height) / gain));
            capSupport(ratio, restored.header, x, z, keep);
        }
        retract(ratio, state, network);
        StoredForm lowered = packer.get();
        ratio.clear();
        if (above(lowered, limits, source, ratio) == 0) return lowered;
        // The first pack is no longer needed while the second is made.
        lowered = null;
        retract(ratio, state, network);
        lowered = packer.get();
        // A column that its supports cannot bring to its limit is left to the next measure.
        outletsBlocked += above(lowered, limits, source, null);
        return lowered;
    }

    /** The limited dry columns that still stand above their limits. With a map, their supports lose all lift. */
    private int above(StoredForm form, Map<Long, Float> limits, TerraceDrainage.HeightSource source,
                      Map<Integer, Double> ratios) {
        var reader = new SpillReader(form).reader();
        var sample = new BlockSample();
        int count = 0;
        for (var limit : limits.entrySet()) {
            int x = (int) (long) limit.getKey(), z = (int) (limit.getKey() >> 32);
            reader.sampleForSpill(x, z, source.height(x, z), sample);
            if (!sample.owned || !Double.isNaN(sample.water) || !((float) sample.height > limit.getValue())) continue;
            count++;
            if (ratios != null) capSupport(ratios, form.header, x, z, 0.0);
        }
        return count;
    }

    /** Returns the largest dry raise in the affected reader footprint and books offending supports. */
    private double raised(StoredForm form, FluvialReader planed, FluvialReader first, TerraceDrainage.BlockBase base,
                          Map<Integer, Double> ratios, DrainageFootprint.Selection footprint, SolveControl control) {
        var h = form.header;
        var now = new SpillReader(form).reader();
        var source = base.source();
        var sample = new BlockSample();
        double worst = 0;
        int edge = DrainageFootprint.FRAME;
        for (var frame : footprint.frames()) {
            control.check();
            int x0 = Math.toIntExact(base.originX() + (long) (int) frame.key() * edge);
            int z0 = Math.toIntExact(base.originZ() + (frame.key() >> 32) * edge);
            // An edge shared by two frames belongs to the frame on its positive side.
            for (int dz = 0; dz < edge; dz++) {
                int z = z0 + dz;
                for (int dx = 0; dx < edge; dx++) {
                    if (!frame.includes(dx, dz)) continue;
                    int x = x0 + dx;
                    float raw = source.height(x, z);
                    if (!Float.isFinite(raw)) continue;
                    now.sampleForSpill(x, z, raw, sample);
                    if (!sample.owned || !Double.isNaN(sample.water)) continue;
                    float height = (float) sample.height;
                    first.sampleForSpill(x, z, raw, sample);
                    if (!sample.owned || !Double.isNaN(sample.water)) continue;
                    float both = (float) sample.height;
                    planed.sampleForSpill(x, z, raw, sample);
                    if (sample.owned && Double.isNaN(sample.water)) both = Math.max(both, (float) sample.height);
                    float above = height - both;
                    if (!(above > 0f)) continue;
                    worst = Math.max(worst, above);
                    if (above > OUTLET_RAISE) {
                        raiseColumns++;
                        capSupport(ratios, h, x, z, 0.0);
                    }
                }
            }
        }
        return worst;
    }

    private void capSupport(Map<Integer, Double> ratios, StoredForm.Header h, int x, int z, double keep) {
        double inv = 1.0 / h.spacing;
        int ix = (int) Math.floor((x - h.originX) * inv);
        int iz = (int) Math.floor((z - h.originZ) * inv);
        for (int j = Math.max(0, iz - 1); j <= Math.min(h.height - 1, iz + 2); j++) {
            for (int i = Math.max(0, ix - 1); i <= Math.min(h.width - 1, ix + 2); i++) {
                int q = j * h.width + i;
                if (changed[q] != 0) ratios.merge(q, keep, Math::min);
            }
        }
    }

    /** The height of the planed node, below which no lift is taken back. */
    private static float planed(ErosionState state, int q) {
        return (state.flags[q] & NodeFlags.WALL) != 0 ? state.z0[q] : state.z[q];
    }

    private float first(int q) {
        Float before = beforeRetraction.get(q);
        return before == null ? surface[q] : before;
    }

    private void retract(Map<Integer, Double> ratios, ErosionState state, ChannelNetwork network) {
        if (ratios.isEmpty()) return;
        int width = state.lattice.width, height = state.lattice.height;
        double rise = OUTLET_SLOPE * state.lattice.spacing;
        // A support scales the share of its first lift that it still keeps.
        var shares = new HashMap<Integer, Double>();
        for (var cap : ratios.entrySet()) {
            shares.put(cap.getKey(), kept.getOrDefault(cap.getKey(), 1.0) * cap.getValue());
        }
        // Beside a retracted support the lift returns over a few nodes. What the support lost also fades
        // out no faster than the slope limit, so a deep retraction has long sides, but a neighbour that
        // already stands below that slope from the support keeps its lift. The cut then has sloping
        // sides that follow the route, and no wall along the lattice rows of the supports.
        var widened = new HashMap<>(shares);
        for (var cap : shares.entrySet()) {
            double share = cap.getValue();
            int q = cap.getKey(), qx = q % width, qz = q / width;
            float floor = planed(state, q);
            double level = floor + share * ((double) first(q) - floor), drop = first(q) - level;
            int reach = Math.max(OUTLET_TAPER, (int) Math.ceil(drop / rise));
            for (int j = Math.max(0, qz - reach); j <= Math.min(height - 1, qz + reach); j++) {
                for (int i = Math.max(0, qx - reach); i <= Math.min(width - 1, qx + reach); i++) {
                    int n = j * width + i;
                    if (changed[n] == 0) continue;
                    double distance = Math.hypot(i - qx, j - qz);
                    double beside = share + distance / OUTLET_TAPER, fall = drop - rise * distance;
                    if (!(beside < 1.0) && !(fall > 0.0)) continue;
                    if (fall > 0.0) {
                        float under = planed(state, n);
                        double lift = (double) first(n) - under;
                        double allowed = Math.max(level + rise * distance, first(n) - fall);
                        if (lift > 0.0) beside = Math.min(beside, Math.max(0.0, (allowed - under) / lift));
                    }
                    if (beside < kept.getOrDefault(n, 1.0)) widened.merge(n, beside, Math::min);
                }
            }
        }
        for (var cap : widened.entrySet()) {
            int q = cap.getKey();
            double share = cap.getValue();
            float floor = planed(state, q);
            if (!shares.containsKey(q)) {
                // The taper lowers ground, it does not bring back the planed node with its walls and its
                // base detail: beside a support a node keeps one raster step of its lift and stays
                // restored ground. A later limit on it can still take the rest.
                double lift = (double) first(q) - floor;
                if (!(lift > StoredForm.DZ_QUANTUM)) continue;
                share = Math.max(share, StoredForm.DZ_QUANTUM / lift);
            }
            if (!(share < kept.getOrDefault(q, 1.0))) continue;
            kept.put(q, share);
            float first = beforeRetraction.computeIfAbsent(q, node -> surface[node]);
            float next = (float) (floor + share * ((double) first - floor));
            if (!(next < surface[q])) continue;
            largestRetraction = Math.max(largestRetraction, (double) first - next);
            surface[q] = next;
            // A support without lift is the planed node again, so a column whose supports all lost
            // their lift reads exactly as it does on the planed form.
            if (next <= floor) {
                changed[q] = 0;
                reverted.add(q);
            }
            if (network != null && network.planformRun != null) network.planformRun.terrain[q] = next;
        }
        book(state);
    }

    /** Takes all lift. Every node reads as the planed node again. */
    private void clear(ErosionState state, ChannelNetwork network) {
        for (int q = 0; q < changed.length; q++) {
            if (changed[q] == 0) continue;
            float floor = planed(state, q);
            float first = beforeRetraction.computeIfAbsent(q, node -> surface[node]);
            kept.put(q, 0.0);
            largestRetraction = Math.max(largestRetraction, (double) first - floor);
            surface[q] = floor;
            changed[q] = 0;
            if (network != null && network.planformRun != null) network.planformRun.terrain[q] = floor;
        }
        book(state);
    }

    /** Rebuilds the local restoration volume book in lattice order after a retraction. */
    private void book(ErosionState state) {
        retractedNodes = beforeRetraction.size();
        nodesWithoutLift = 0;
        for (int q : beforeRetraction.keySet()) {
            if (changed[q] == 0) nodesWithoutLift++;
        }
        restored = filled = source = heightChange = 0;
        raisedNodes = filledNodes = 0;
        for (int i = 0; i < changed.length; i++) {
            if (changed[i] == 0) continue;
            double delta = (double) surface[i] - planed(state, i);
            if (!(delta > 0.0)) continue;
            if (changed[i] == RESTORED) { raisedNodes++; restored += delta; }
            else { filledNodes++; filled += delta; }
            source += delta;
            heightChange += delta;
        }
    }

    private void move(int node, float height, byte kind) {
        double raise = (double) height - surface[node];
        if (!(raise > 0.0)) return;
        if (kind == RESTORED) { raisedNodes++; restored += raise; }
        else { filledNodes++; filled += raise; }
        heightChange += raise;
        double before = surface[node];
        surface[node] = height;
        source += (double) surface[node] - before;
        changed[node] = kind;
    }

    private void fill(HydrologyInput in, ErosionState st, ErosionSolver.Result solved, ChannelNetwork net, float[] weight) {
        Lattice grid = st.lattice;
        float[] levels = new float[grid.size];
        Arrays.fill(levels, Float.POSITIVE_INFINITY);
        byte[] settled = new byte[grid.size];
        for (ChannelNetwork.Stream stream : net.streams) {
            if (stream.shoulder == null) continue;
            for (int q = 0; q < stream.x.length; q++) {
                if (!Float.isFinite(stream.shoulder[q])) continue;
                double x = stream.x[q], z = stream.z[q];
                double radius = 0.5 * stream.width[q] + 0.75 * grid.spacing;
                int a = Math.max(1, (int) Math.ceil((x - radius - in.originX) / grid.spacing));
                int b = Math.min(grid.width - 2, (int) Math.floor((x + radius - in.originX) / grid.spacing));
                int c = Math.max(1, (int) Math.ceil((z - radius - in.originZ) / grid.spacing));
                int d = Math.min(grid.height - 2, (int) Math.floor((z + radius - in.originZ) / grid.spacing));
                for (int j = c; j <= d; j++) {
                    for (int i = a; i <= b; i++) {
                        int node = j * grid.width + i;
                        if (!(weight[node] > 0) || !BeltPlaning.movable(st, node)) continue;
                        double e = Math.hypot(in.originX + i * grid.spacing - x, in.originZ + j * grid.spacing - z);
                        if (e > radius) continue;
                        double wall = Math.max(0, e - 0.5 * stream.width[q]);
                        double bank = stream.water[q] + in.read.freeboard;
                        levels[node] = (float) Math.min(levels[node], Math.max(bank, bank + 0.7 * wall));
                    }
                }
            }
        }
        var queue = new NodeHeap(65536);
        // Only the affected catchments can be filled. Their unmodified neighbours, lakes and draw-line bed are open.
        for (int i = 0; i < grid.size; i++) {
            if (!(weight[i] > 0) || !BeltPlaning.movable(st, i)) continue;
            if (levels[i] < Float.POSITIVE_INFINITY) {
                levels[i] = Math.min(levels[i], surface[i]);
                settled[i] = 2;
                queue.push(levels[i], i);
                continue;
            }
            float rim = Float.POSITIVE_INFINITY;
            for (int k : grid.offset) {
                int neighbour = i + k;
                if (weight[neighbour] > 0 && BeltPlaning.movable(st, neighbour) || st.wall(neighbour)) continue;
                rim = Math.min(rim, (st.flags[neighbour] & NodeFlags.LAKE) != 0 ? st.z[neighbour] : surface[neighbour]);
            }
            if (rim < Float.POSITIVE_INFINITY) {
                levels[i] = Math.max(surface[i], rim);
                queue.push(levels[i], i);
            }
        }
        while (!queue.isEmpty()) {
            int at = queue.pop();
            if ((settled[at] & 1) != 0) continue;
            settled[at] |= 1;
            for (int k : grid.offset) {
                int i = at + k;
                if ((settled[i] & 1) != 0 || !(weight[i] > 0) || !BeltPlaning.movable(st, i)) continue;
                float candidate = Math.max(surface[i], levels[at]);
                if (candidate < levels[i]) {
                    levels[i] = candidate;
                    queue.push(candidate, i);
                }
            }
        }
        for (int i = 0; i < grid.size; i++) {
            if (settled[i] != 1 || !(levels[i] > surface[i] + 0.01f)) continue;
            // An unworked node may be restored up to the RTF datum. Above it, filling is confined to the valley zone.
            boolean valley = changed[i] != 0
                || (solved.upliftTouched == null ? st.z[i] != st.z0[i] : solved.upliftTouched[i]);
            move(i, valley ? levels[i] : Math.min(levels[i], st.z0[i]), FILLED);
        }
    }

    Map<String, Object> asMap(double cellArea) {
        Map<String, Object> book = new LinkedHashMap<>();
        book.put("restoredNodes", raisedNodes);
        book.put("filledNodes", filledNodes);
        book.put("restoredGround", restored * cellArea);
        book.put("pocketFill", filled * cellArea);
        book.put("source", source * cellArea);
        book.put("groundChange", heightChange * cellArea);
        book.put("massResidual", (source - heightChange) * cellArea);
        book.put("outletRounds", outletRounds);
        book.put("outletWholeRounds", outletWholeRounds);
        book.put("outletsRemovedFor", outletsRemovedFor);
        book.put("outletsReleased", outletsReleased);
        book.put("outletLiftCleared", outletLiftCleared);
        book.put("outletsLeft", outletsLeft);
        book.put("outletsBlocked", outletsBlocked);
        book.put("outletPanelsRead", outletPanels);
        book.put("outletRoutes", outletRoutes);
        book.put("outletsUnresolved", outletsUnresolved);
        book.put("outletCappedColumns", outletColumns);
        book.put("outletRetractedNodes", retractedNodes);
        book.put("outletNodesWithoutLift", nodesWithoutLift);
        book.put("outletLargestRetraction", largestRetraction);
        book.put("outletLargestRaise", largestRaise);
        book.put("outletRaiseColumns", raiseColumns);
        return book;
    }
}
