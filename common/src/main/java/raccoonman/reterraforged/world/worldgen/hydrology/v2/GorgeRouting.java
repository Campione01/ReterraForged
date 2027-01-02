package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.IntToDoubleFunction;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GorgeCourses.*;

/** The two solves share the plateau survey, neck motion and sparse reroute. Positions are local to the lattice origin. */
public final class GorgeRouting implements AutoCloseable {
    private final ErosionState state;
    private final Lattice grid;
    private final FlowRouting flow;
    private final ErosionParameters erosion;
    private final CourseRules rules;
    private final SolveControl control;
    private final BlockCompositionAssembly.Lease lease;
    private final Ground land;
    private final double ox, oz;
    private final List<Course> candidates = new ArrayList<>();
    private final List<Trunk> trunks = new ArrayList<>();
    private final EnumMap<Reason, Integer> excluded = new EnumMap<>(Reason.class);
    private final boolean metrics;
    private final FloorShape.Rule rule;
    private long[] floor;
    private int floorCount;
    private final List<Window> reaches = new ArrayList<>();
    private long surveyNanos, motionNanos;
    private int surveyed, eligible, windows, nodes;
    private long reserved, capacity, work, retained;
    private ErosionParameters planation;

    private record Trunk(int[] nodes, float[] before, ChannelNetwork.Stream stream, int first) {}
    private record Window(Trunk trunk, int lo, int hi, double[] width, double[] slope, double[] spans, double[] reach) {
        long scratch() { return 2048L * (hi - lo) + 32768; }
    }

    private GorgeRouting(ErosionState state, FlowRouting flow, ErosionParameters erosion, SolveControl control, boolean survey) {
        this.state = state;
        grid = state.lattice;
        this.flow = flow;
        this.erosion = erosion;
        this.control = control;
        lease = control.riverLease();
        ox = state.floorRule.originX();
        oz = state.floorRule.originZ();
        rules = new CourseRules(state.floorRule.widths(), grid.spacing, new ReadParameters());
        rule = state.floorRule;
        metrics = !survey && Boolean.getBoolean("rtf.fluvial.memoryMetrics");
        land = new Ground(grid, state.z, state.flags, flow.receiver, state.lakeId, state.lakeLevel, state.z0);
    }

    /** Full's drainage changes each epoch. Keep only the current trunk shares through transport and planation. */
    static GorgeRouting beforeFloors(ErosionState state, FlowRouting flow, ErosionParameters p, SolveControl control) {
        if (state.floorRule == null || !RiverPieces.GORGES.on()) return null;
        var route = new GorgeRouting(state, flow, p, control, true);
        try {
            route.floor = new long[0];
            route.trunks(false);
            if (route.floorCount == 0) {
                route.close();
                return null;
            }
            long live = 8192 + 8L * route.floor.length;
            route.lease.releaseReserved(GorgeTrace.PART, route.reserved - live);
            route.reserved = live;
            Arrays.sort(route.floor, 0, route.floorCount);
            state.floorRule = new FloorShape.Rule(route.rule.widths(), route.ox, route.oz, route::share);
            return route;
        } catch (RuntimeException | Error failure) {
            route.close();
            throw failure;
        }
    }

    private double share(int node) {
        long key = (long) node << 32;
        int pos = Arrays.binarySearch(floor, 0, floorCount, key);
        if (pos < 0) pos = -pos - 1;
        return pos < floorCount && (floor[pos] >>> 32) == node ? Float.intBitsToFloat((int) floor[pos]) : 0;
    }

    /** After Quick's spill budgets, while the raw terrain, area and stack are still live. */
    public static boolean quick(ErosionState state, FlowRouting flow, ErosionParameters erosion, RowParallel rows,
                                SolveControl control) {
        return quick(state, flow, erosion, rows, control, erosion);
    }

    public static boolean quick(ErosionState state, FlowRouting flow, ErosionParameters erosion, RowParallel rows,
                                SolveControl control, ErosionParameters planation) {
        if (!RiverPieces.GORGES.on()) return false;
        try (var route = new GorgeRouting(state, flow, erosion, control, false)) {
            route.planation = planation;
            return route.apply(null, null, rows);
        }
    }

    static ChannelNetwork redraw(HydrologyInput in, ErosionSolver.Result solved, ChannelNetwork reference, boolean typed,
                                 OwnedBase support, RiverKinds.Land kindLand, boolean statistics) {
        var p = in.erosion;
        try (var rows = new RowParallel(p.threads, in.threadFactory, in.control)) {
            if (!full(solved, p, reference, rows, in.control)) return reference;
        }
        PublicationProgress.report(in.control, PublicationProgress.Step.GORGES, 1, 2);
        NetworkWorkspace.prepare(in, solved.state, solved.routing, statistics);
        var selection = solved.epochEvents == null ? null : ActiveChannelSelection.select(solved.state, solved.routing,
            in.originX, in.originZ, in.network.areaChannel, in.control);
        var drawn = ChannelNetwork.extract(solved.state, solved.routing, in.network, in.originX, in.originZ, p.threads,
            in.threadFactory, p.beltPlaneMax > 0, !typed, p.epochFlow && p.uplift(), selection,
            !in.read.c4Hydraulics && solved.epochPlanform == null ? null : solved.fineCorridors,
            solved.adaptiveFlow, support, in.control, kindLand);
        if (kindLand != null) {
            long retired = 0;
            for (var stream : reference.streams) if (stream.kinds != null) retired += stream.kinds.bytes();
            if (retired != 0) in.control.riverLease().retire(RiverTable.PART, retired);
        }
        PublicationProgress.report(in.control, PublicationProgress.Step.GORGES, 1, 1);
        return drawn;
    }

    static boolean full(ErosionSolver.Result solved, ErosionParameters erosion, ChannelNetwork reference,
                        RowParallel rows, SolveControl control) {
        if (!RiverPieces.GORGES.on()) return false;
        try (var route = new GorgeRouting(solved.state, solved.routing, erosion, control, false)) {
            return route.apply(reference, solved.upliftTouched, rows);
        }
    }

    /** The ordinary lake and fan passes can change the neighbours of the new channel. */
    public static void keep(ErosionState state, FlowRouting flow) {
        if (state.gorges != null) state.gorges.keep(state, flow);
    }

    /** Both the final course drawing and the fan reroute have taken their copy. */
    public static void release(ErosionState state, SolveControl control) {
        if (state.gorges != null) {
            control.riverLease().retire(GorgeTrace.PART, state.gorges.bytes());
            state.gorges = null;
        }
    }

    private void reserve() {
        // Survey columns, motion meshes and the final sparse patch have disjoint lifetimes.
        reserve(8192 + 24L * nodes + retained + Math.max(64L * nodes, Math.max(work, capacity)));
    }

    private void reserve(long total) {
        if (total > reserved) {
            lease.reserveRequired(GorgeTrace.PART, total - reserved);
            reserved = total;
        }
    }

    @Override public void close() {
        if (floor != null) state.floorRule = rule;
        if (reserved != 0) lease.releaseReserved(GorgeTrace.PART, reserved);
    }

    private boolean apply(ChannelNetwork network, boolean[] touched, RowParallel rows) {
        long begin = System.nanoTime();
        boolean quick = network == null;
        Result result;
        try {
            if (quick) trunks(true);
            else for (var s : network.streams) {
                for (int a = 0; a < s.nodes.length;) {
                    if (!big(s.nodes[a])) { a++; continue; }
                    int b = a + 1;
                    while (b < s.nodes.length && big(s.nodes[b])) b++;
                    nodes += b - a;
                    reserve();
                    trunks.add(new Trunk(Arrays.copyOfRange(s.nodes, a, b), null, s, a));
                    a = b;
                }
            }
            Incision cut = quick ? incision() : null;
            for (var trunk : trunks) {
                control.check();
                survey(trunk, cut);
            }
            surveyNanos = System.nanoTime() - begin;
            move(rows);
            motionNanos = System.nanoTime() - begin - surveyNanos;
            if (candidates.isEmpty()) {
                report(null, begin);
                return false;
            }
            result = GorgeCourses.plan(land, candidates.toArray(Course[]::new), rows, size -> {
                // Patch 37 B, order and heap up to 20 B. The result and trace replace the flood workspace.
                capacity = 96L * size;
                reserve();
            }, erosion.cliffSlope, cut, state.epochWriteMask);
            report(result, begin);
        } finally {
            // The prediction never reaches sediment, area or the real incision as a first cut.
            if (quick) for (var trunk : trunks) {
                for (int i = 0; i < trunk.nodes.length; i++) state.z[trunk.nodes[i]] = trunk.before[i];
            }
        }
        if (result.moves().length == 0) return false;
        var trace = new GorgeTrace(state, result, candidates);
        lease.allocated(GorgeTrace.PART, trace.bytes());
        reserved -= trace.bytes();
        state.gorges = trace;
        place(result, quick, touched, rows);
        result.commitSupport(state.epochWriteMask);
        return true;
    }

    private boolean big(int node) {
        return node >= 0 && flow.area[node] >= rules.network.areaChannel && !NodeFlags.fixed(state.flags[node])
            && rules.network.baseWidth(flow.area[node]) >= MIN_WIDTH;
    }

    private Incision incision() {
        retained += AdaptiveLeaves.arrayBytes(8L * nodes);
        reserve();
        long[] before = new long[nodes];
        int at = 0;
        for (var trunk : trunks) {
            for (int i = 0; i < trunk.nodes.length; i++) {
                before[at++] = (long) trunk.nodes[i] << 32 | Integer.toUnsignedLong(Float.floatToRawIntBits(trunk.before[i]));
            }
        }
        Arrays.sort(before);
        return new Incision(state, erosion, before, planation);
    }

    private int donor(int node) {
        int best = -1;
        for (int step : grid.offset) {
            int d = node + step;
            if (flow.receiver[d] != node || NodeFlags.fixed(state.flags[d])) continue;
            if (best < 0 || flow.area[d] > flow.area[best] || flow.area[d] == flow.area[best] && d < best) best = d;
        }
        return best;
    }

    // The stack reaches a receiving trunk before its tributaries. Only a large tributary opens another trunk.
    private void trunks(boolean quick) {
        IntToDoubleFunction projection = quick ? StreamPowerIncision.projected(state, flow, erosion) : null;
        for (int q = 0; q < flow.stackSize; q++) {
            int tail = flow.stack[q];
            if ((q & 65535) == 0) control.check();
            if (!big(tail)) continue;
            int out = flow.receiver[tail];
            if (out < 0 || big(out) && donor(out) == tail) continue;
            int n = 1;
            for (int i = donor(tail); big(i); i = donor(i)) n++;
            if (quick) {
                nodes += n;
                reserve();
            } else {
                if ((n - 1) * grid.distance[1] < MIN_WIDTH * TWO_BENDS_WIDTHS) continue;
                // One path, four double columns, reasons and the prefix/suffix selection scratch.
                reserve(8192 + 56L * n + 8L * floor.length);
            }
            int[] path = new int[n];
            float[] before = quick ? new float[n] : null;
            for (int j = n - 1, i = tail; j >= 0; j--, i = donor(i)) {
                path[j] = i;
                if (quick) before[j] = state.z[i];
            }
            var trunk = new Trunk(path, before, null, 0);
            if (!quick) {
                survey(trunk, null);
                continue;
            }
            trunks.add(trunk);
            for (int j = n - 1; j >= 0; j--) {
                int i = path[j];
                if ((state.flags[i] & NodeFlags.LAKE_OUTLET) == 0) state.z[i] = (float) projection.applyAsDouble(i);
            }
        }
    }

    private void survey(Trunk trunk, Incision cut) {
        int[] path = trunk.nodes;
        int n = path.length;
        if (n < 2 || (n - 1) * grid.distance[1] < MIN_WIDTH * TWO_BENDS_WIDTHS) return;
        double[] arc = new double[n], raw = new double[n], widths = new double[n], spans = new double[n];
        double[] slope = floor == null ? new double[n] : null;
        Reason[] reason = new Reason[n];
        for (int i = 0; i < n; i++) {
            raw[i] = state.z0[path[i]];
            widths[i] = rules.network.baseWidth(flow.area[path[i]]);
            if (i > 0) arc[i] = arc[i - 1] + grid.distance[flow.direction[path[i - 1]]];
        }
        for (int i = 0; i < n; i++) {
            surveyed++;
            double grade = Math.abs(ChannelNetwork.slopeOver(raw, arc, i, widths[i] * TWO_BENDS_WIDTHS));
            if (slope != null) slope[i] = grade;
            reason[i] = surveyStation(trunk, i, widths[i], grade, cut, spans);
        }
        double[] reach = raw;
        GorgeFloor.select(reason, arc, widths, spans, reach);
        for (int i = 0; i < n;) {
            if (reason[i] != null) {
                int lo = i++;
                while (i < n && reason[i] == reason[lo]) i++;
                if (metrics) {
                    excluded.merge(reason[lo], i - lo, Integer::sum);
                    if (reason[lo] == Reason.BROAD) reportBroad(path, lo, i - 1, spans, reach);
                }
                continue;
            }
            int lo = i++;
            while (i < n && reason[i] == null) i++;
            eligible++;
            if (floor != null) {
                if (floorCount + i - lo > floor.length) {
                    int size = Math.max(floorCount + i - lo, floor.length * 2);
                    reserve(8192 + 56L * n + 8L * (floor.length + size));
                    floor = Arrays.copyOf(floor, size);
                }
                for (int j = lo; j < i; j++) {
                    float fraction = (float) endShare(arc[j] - arc[lo], arc[i - 1] - arc[j], widths[lo], widths[i - 1]);
                    floor[floorCount++] = ((long) path[j] << 32) | Float.floatToRawIntBits(fraction);
                }
                continue;
            }
            retained += (metrics ? 176L : 160L) * (i - lo);
            reserve();
            if (metrics) System.err.println("RTF_GORGE_WINDOW trunk=" + path[0] + " first=" + lo + " last=" + (i - 1)
                + " river=" + path[lo]);
            var window = new Window(trunk, lo, i, Arrays.copyOfRange(widths, lo, i), Arrays.copyOfRange(slope, lo, i),
                metrics ? Arrays.copyOfRange(spans, lo, i) : null, metrics ? Arrays.copyOfRange(reach, lo, i) : null);
            reaches.add(window);
            work = Math.max(work, window.scratch());
        }
    }

    private Reason surveyStation(Trunk trunk, int i, double width, double slope, Incision cut, double[] spans) {
        int[] path = trunk.nodes;
        int node = path[i];
        int spread = (int) Math.ceil(width / grid.spacing);
        int a = path[Math.max(0, i - spread)], b = path[Math.min(path.length - 1, i + spread)];
        double dx = b % grid.width - a % grid.width, dz = b / grid.width - a / grid.width;
        double along = Math.hypot(dx, dz);
        double x = node % grid.width * grid.spacing, z = node / grid.width * grid.spacing;
        double water = trunk.stream == null ? state.z[node] - rules.network.freeboard
            : ChannelNetwork.valueAt(trunk.stream.water, trunk.stream.param, trunk.first + i);
        double nx = dz / along, nz = -dx / along;
        double riseLeft = land.wall(x, z, nx, nz, width) - water;
        double riseRight = land.wall(x, z, -nx, -nz, width) - water;
        Reason reason = null;
        if ((state.flags[node] & NodeFlags.LAKE_OUTLET) != 0) reason = Reason.LAKE;
        else if (!state.epochLandAllowed(node)) reason = Reason.EDGE;
        else if (slope > MAX_RAW_SLOPE) reason = Reason.SLOPE;
        else {
            spans[i] = GorgeFloor.widths(land, cut, node, nx, nz, width);
            if (Math.min(riseLeft, riseRight) < MIN_RELIEF) reason = Reason.RELIEF;
        }
        return reason;
    }

    // A batch spends at most the space of the largest mesh. Only the coordinator publishes in trunk order.
    private void move(RowParallel rows) {
        reserve();
        Course[] drawn = new Course[reaches.size()];
        for (int i = 0; i < drawn.length;) {
            int first = i;
            long batch = 0;
            while (i < drawn.length && batch + reaches.get(i).scratch() <= work) batch += reaches.get(i++).scratch();
            rows.forTasks(i - first, index -> {
                var r = reaches.get(first + index);
                drawn[first + index] = draw(r.trunk, r.lo, r.hi, r.width, r.slope);
            });
        }
        for (int i = 0; i < drawn.length; i++) {
            if (drawn[i] != null) candidates.add(drawn[i]);
            else if (metrics) excluded.merge(Reason.SHORT, reaches.get(i).width.length, Integer::sum);
        }
        windows = candidates.size();
        if (!metrics) reaches.clear();
    }

    private Course draw(Trunk trunk, int lo, int hi, double[] width, double[] slope) {
        int n = hi - lo;
        double[] half = new double[n];
        double[][] axis = new double[2][n];
        double[] water = new double[n], grade = new double[n], ramp = new double[n];
        var inlets = new ArrayList<Inlet>();
        var own = new HashSet<Integer>();
        for (int i = 0; i < n; i++) {
            int node = trunk.nodes[lo + i];
            own.add(node);
            var s = trunk.stream;
            if (s == null || i == 0 || i == n - 1) {
                axis[0][i] = node % grid.width * grid.spacing;
                axis[1][i] = node / grid.width * grid.spacing;
            } else {
                double t = trunk.first + lo + i;
                axis[0][i] = ChannelNetwork.valueAt(s.x, s.param, t) - ox;
                axis[1][i] = ChannelNetwork.valueAt(s.z, s.param, t) - oz;
            }
            grade[i] = state.z[node];
            water[i] = s == null ? grade[i] - rules.network.freeboard
                : ChannelNetwork.valueAt(s.water, s.param, trunk.first + lo + i);
            // The cut exposes intact rock up to its critical slope, beyond the narrow floor.
            ramp[i] = erosion.criticalSlopeFor(state.kRock[node]);
            if (i > 0 && i + 1 < n) branches(inlets, node, trunk.nodes[lo + i - 1], i);
        }
        if (trunk.stream == null) axis = CourseLine.smoothAxis(axis, width, rules);
        int id = trunk.nodes[lo];
        var surface = new GorgeLand(rules, axis, width, id);
        for (int i = 0; i < n; i++) {
            surface.rock[i] = state.kRock[trunk.nodes[lo + i]];
            half[i] = HALF_WIDTH * width[i];
            room(surface, i, -1, water[i], own, inlets);
            room(surface, i, 1, water[i], own, inlets);
        }
        double[] x = new double[n], z = new double[n];
        if (surface.move(id, water, x, z, new PlanformGeometry.MeshBuffer()) == 0) return null;
        return new Course(id, axis[0], axis[1], x, z, width, slope, water, grade,
            half, half, ramp, inlets.toArray(Inlet[]::new), Arrays.copyOfRange(trunk.nodes, lo, hi));
    }

    private void branches(List<Inlet> inlets, int node, int up, int station) {
        for (int step : grid.offset) {
            int branch = node + step;
            if (branch == up || flow.receiver[branch] != node || NodeFlags.fixed(state.flags[branch])) continue;
            if (flow.area[branch] < rules.network.areaChannel && (state.flags[branch] & NodeFlags.LAKE_OUTLET) == 0) continue;
            double approach = CourseApproach.length(rules.network.baseWidth(flow.area[branch]));
            double length = grid.distance[flow.direction[branch]];
            while (length < approach && (state.flags[branch] & NodeFlags.LAKE_OUTLET) == 0) {
                int next = donor(branch);
                if (next < 0) break;
                branch = next;
                length += grid.distance[flow.direction[branch]];
            }
            inlets.add(new Inlet(branch, station));
        }
    }

    // The active floor ends at the bank. Motion can use the wider plateau above it.
    private void room(GorgeLand surface, int i, int sign, double water,
                        HashSet<Integer> own, List<Inlet> inlets) {
        double limit = surface.free(i, sign);
        double step = grid.spacing, space = 0;
        double ax = surface.axis[0][i], az = surface.axis[1][i];
        boolean rim = false;
        for (double d = step; d < limit + step; d += step) {
            double at = Math.min(d, limit);
            double x = ax + sign * surface.normal[0][i] * at, z = az + sign * surface.normal[1][i] * at;
            int node = land.nearest(x, z);
            if (!land.dry(node) || !state.epochLandAllowed(node) || (state.flags[node] & NodeFlags.LAKE_OUTLET) != 0
                || big(node) && !own.contains(node)) break;
            if (land.original()[node] - water >= MIN_RELIEF) rim = true;
            else if (rim) break;
            space = at;
        }
        for (Inlet inlet : inlets) {
            int node = inlet.node();
            double x = node % grid.width * step - ax, z = node / grid.width * step - az;
            double across = sign * (x * surface.normal[0][i] + z * surface.normal[1][i]);
            if (across <= 0) continue;
            double approach = CourseApproach.length(rules.network.baseWidth(flow.area[node]));
            double along = x * surface.normal[1][i] - z * surface.normal[0][i];
            if (Math.abs(along) < approach) {
                space = Math.min(space, Math.max(0, across - Math.sqrt(approach * approach - along * along)));
            }
        }
        if (!rim) space = 0;
        if (sign < 0) surface.left[i] = surface.freeLeft[i] = space;
        else surface.right[i] = surface.freeRight[i] = space;
    }

    private void place(Result result, boolean quick, boolean[] touched, RowParallel rows) {
        double[] delta = quick ? null : new double[result.node().length];
        BitSet drainage = null;
        if (!quick && state.starts != null) {
            reserve(reserved + NetworkWorkspace.maskBytes(grid.size, state.regions));
            drainage = new BitSet(grid.size);
        }
        for (int i = 0; i < result.node().length; i++) {
            int node = result.node()[i], next = result.receiver()[i];
            if (drainage != null) {
                drainage.set(node);
                // The old branch can lose its last donor even outside the cut.
                if (flow.receiver[node] >= 0) drainage.set(flow.receiver[node]);
            }
            float before = state.z[node], after = result.height()[i];
            state.z[node] = quick ? Math.max(before, after) : after;
            if (!quick && after < before) state.takeAlluvium(node, before - after);
            if (touched != null) touched[node] = true;
            if (result.kind()[i] == FLOOR) state.flags[node] |= NodeFlags.FLOODPLAIN;
            else state.flags[node] &= ~NodeFlags.FLOODPLAIN;
            if (next == flow.receiver[node]) continue;
            if (!quick) {
                transfer(delta, flow.receiver[node], -flow.area[node]);
                transfer(delta, next, flow.area[node]);
            }
            GorgeTrace.direct(grid, flow, node, next);
        }
        flow.buildStack(state, rows);
        // Quick has its own lake budgets. Full already has the actual epoch discharge, including adaptive ports.
        if (!quick) for (int q = flow.stackSize - 1; q >= 0; q--) {
            int node = flow.stack[q], k = state.gorges.index(node);
            if (drainage != null && drainage.get(node) && flow.receiver[node] >= 0 && !NodeFlags.fixed(state.flags[node])) {
                drainage.set(flow.receiver[node]);
            }
            if (k < 0 || delta[k] == 0) continue;
            flow.area[node] = (float) Math.max(0, flow.area[node] + delta[k]);
            transfer(delta, flow.receiver[node], delta[k]);
        }
        if (drainage != null) state.starts.reroute(state, flow, control, drainage);
    }

    private void transfer(double[] delta, int node, double volume) {
        while (node >= 0 && !NodeFlags.fixed(state.flags[node])) {
            int k = state.gorges.index(node);
            if (k >= 0) {
                delta[k] += volume;
                return;
            }
            flow.area[node] += (float) volume;
            node = flow.receiver[node];
        }
    }

    private String floorMetrics(int[] path, int offset, int first, int last, double[] spans, double[] reach) {
        double total = 0, length = 0, widest = 0, broadest = 0;
        for (int i = first; i <= last; i++) {
            widest = Math.max(widest, spans[i]);
            broadest = Math.max(broadest, reach[i]);
            if (i == first) continue;
            double link = grid.distance[flow.direction[path[offset + i - 1]]];
            total += 0.5 * (spans[i - 1] + spans[i]) * link;
            length += link;
        }
        int a = path[offset + first], m = path[offset + (first + last) / 2], b = path[offset + last];
        return String.format(Locale.ROOT, "trunk=%d oldFirst=%d oldLast=%d oldFrom=%.0f,%.0f oldMid=%.0f,%.0f oldTo=%.0f,%.0f "
            + "floorWidths=%.5f floorMaxWidths=%.5f reachMaxWidths=%.5f", path[0], offset + first, offset + last,
            ox + a % grid.width * grid.spacing, oz + a / grid.width * grid.spacing,
            ox + m % grid.width * grid.spacing, oz + m / grid.width * grid.spacing,
            ox + b % grid.width * grid.spacing, oz + b / grid.width * grid.spacing,
            length == 0 ? spans[first] : total / length, widest, broadest);
    }

    private void reportBroad(int[] path, int first, int last, double[] spans, double[] reach) {
        System.err.println("RTF_GORGE_BROAD river=" + path[first] + " reason=" + Reason.BROAD + " "
            + floorMetrics(path, 0, first, last, spans, reach));
    }

    private void report(Result result, long begin) {
        if (!metrics) return;
        System.err.printf(Locale.ROOT, "RTF_GORGE_PRICE surveyMs=%.1f motionMs=%.1f planMs=%.1f planBytes=%d%n",
            surveyNanos / 1e6, motionNanos / 1e6, (System.nanoTime() - begin - surveyNanos - motionNanos) / 1e6,
            result == null ? 0 : result.work().peakBytes());
        System.err.println("RTF_GORGE_EXCLUDED stations=" + excluded);
        var reasons = new EnumMap<Reason, Integer>(Reason.class);
        int edits = 0, moves = 0;
        double length = 0, straight = 0, depth = 0;
        int samples = 0;
        if (result != null) {
            for (var failure : result.refused()) {
                reasons.merge(failure.reason(), 1, Integer::sum);
                System.err.println("RTF_GORGE_REFUSED river=" + failure.river() + " first=" + failure.first()
                    + " last=" + failure.last() + " reason=" + failure.reason());
            }
            for (int k = 0; k < result.node().length; k++) if (state.z[result.node()[k]] != result.height()[k]) edits++;
            moves = result.moves().length;
            for (var move : result.moves()) {
                double[] x = move.x(), z = move.z();
                int last = x.length - 1;
                double span = Math.hypot(x[0] - x[last], z[0] - z[last]), arc = 0;
                double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
                var course = candidates.stream().filter(c -> c.id() == move.river()).findFirst().orElseThrow();
                var window = reaches.stream().filter(w -> w.trunk.nodes[w.lo] == move.river()).findFirst().orElseThrow();
                for (int i = 0; i <= last; i++) {
                    if (i != 0) arc += Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]);
                    double d = state.z0[land.nearest(x[i], z[i])] - course.water()[i + move.first()];
                    low = Math.min(low, d);
                    high = Math.max(high, d);
                    depth += d;
                    samples++;
                }
                length += arc;
                straight += span;
                System.err.printf(Locale.ROOT, "RTF_GORGE river=%d first=%d last=%d mid=%.0f,%.0f length=%.1f span=%.1f "
                    + "ratio=%.3f depth=%.1f..%.1f %s%n", move.river(), move.first(), move.last(), ox + x[last / 2],
                    oz + z[last / 2], arc, span, arc / span, low, high,
                    floorMetrics(window.trunk.nodes, window.lo, move.first(), move.last(), window.spans, window.reach));
            }
        }
        System.err.printf(Locale.ROOT, "RTF_GORGES surveyed=%d eligible=%d windows=%d moved=%d refused=%s edits=%d land=%d "
            + "length=%.1f straight=%.1f depthMean=%.2f scratch=%d millis=%d%n", surveyed, eligible, windows, moves,
            reasons, edits, state.activeCount, length, straight, depth / Math.max(1, samples), reserved,
            (System.nanoTime() - begin) / 1_000_000);
    }
}
