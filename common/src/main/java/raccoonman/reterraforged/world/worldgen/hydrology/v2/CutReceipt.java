package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Optional witness of one ordinary incision proposal, distinct from the accepted
 * height and sediment. Heights are in the epoch datum, times in fractions of a step. */
final class CutReceipt {
    enum Exit { COVER_SPENT, CONTACT, STEP_END, THRESHOLD, RATE_ZERO }

    record Layer(int kind, boolean mobile, double entry, double exit, double boundary,
                 double k, double goal, double rate, double cover, double start, double end, Exit reason) {}

    // Coordinates locate material centres, not a retained page index. The support
    // interval is local to this directed edge until a reach binds its own u.
    record Key(String domain, int epoch, int x, int z, int toX, int toZ, double u0, double u1) {}

    record Accepted(Key key, double area, double cellArea, double receiver, double initial,
                    double ordinary, double afterFloor, double afterSlope, double bankFloor, double accepted,
                    double cover, double kdt, List<Layer> layers) {
        double volume() { return (initial - accepted) * cellArea; }
        double collapse() { return Math.max(0, afterFloor - accepted) * cellArea; }
    }

    /** The receiver's control is already updated. Water is a freeboard proxy, not a released surface. */
    record Face(double control, double water, double lowering, double cover) {}

    final List<Layer> layers;
    CutReceipt() { this(true); }
    CutReceipt(boolean detail) { layers = detail ? new ArrayList<>(3) : null; }

    // The trial and CPU counters reuse scalar witnesses. Both integration
    // methods measure fractions of one solver step, never physical years.
    double spent;
    int segments;
    void resetClock() {
        remaining = 1;
        spent = 0;
        segments = 0;
    }
    double remaining = 1;
    Accepted result;

    void segment(int kind, boolean mobile, double entry, double exit, double boundary, double k,
                 double goal, double rate, double cover, double left, Exit reason) {
        double next = Math.clamp(left, 0.0, remaining);
        if (layers != null) layers.add(new Layer(kind, mobile, entry, exit, boundary, k, goal, rate, cover,
            1 - remaining, 1 - next, reason));
        // The last endpoint is authoritative. Do not accumulate rounding
        // error by re-adding the durations of many adjacent intervals.
        spent = 1 - next;
        segments++;
        remaining = next;
    }

    /** Local to one drainage chunk. Only enabled for preparation diagnostics. */
    static final class Totals {
        private final CutReceipt scalar = new CutReceipt(false);
        private final java.lang.management.ThreadMXBean threads = java.lang.management.ManagementFactory.getThreadMXBean();
        private long cpuNs, calls, pieces;
        private double maxError, longest;

        long cpu() {
            return threads.isCurrentThreadCpuTimeSupported() ? threads.getCurrentThreadCpuTime() : -1;
        }

        CutReceipt clock() {
            scalar.resetClock();
            return scalar;
        }

        void record(CutReceipt cut, long start) {
            cpuNs += start < 0 ? 0 : cpu() - start;
            calls++;
            pieces += cut.segments;
            longest = Math.max(longest, cut.spent);
            maxError = Math.max(maxError, Math.abs((cut.remaining + cut.spent) - 1));
        }

        void add(Totals other) {
            cpuNs += other.cpuNs;
            calls += other.calls;
            pieces += other.pieces;
            longest = Math.max(longest, other.longest);
            maxError = Math.max(maxError, other.maxError);
        }

        void publish(int epoch, StreamPowerIncision.CutTime mode) {
            System.err.println("RTF_CUT_TIME epoch=" + epoch + " mode=" + mode + " calls=" + calls
                + " segments=" + pieces + " longest=" + longest + " maxError=" + maxError
                + " cpuNs=" + (StreamPowerIncision.Geology.cpu() < 0 ? -1 : cpuNs));
            cpuNs = calls = pieces = 0;
            maxError = longest = 0;
        }
    }

    /** Small optional longitudinal sample. Publication only after commit, in
     * world-row order. No site participates in selection of erosion events. */
    static final class Trace {
        private final String domain;
        private final int[] sites;
        private final CutReceipt[] samples;
        private final ErosionState state;
        private final FlowRouting flow;
        private final StringBuilder log = new StringBuilder();
        private long coordinator;
        private int epoch;

        static Trace open(String domain, ErosionState state, FlowRouting flow) {
            String spec = System.getProperty("rtf.fluvial.cutSites", "");
            if (spec.isEmpty()) return null;
            int[] nodes = Arrays.stream(spec.split(",")).mapToInt(pair -> {
                String[] parts = pair.split(":");
                var grid = state.lattice;
                double col = (Integer.parseInt(parts[0]) - state.epochOriginX) / grid.spacing;
                double row = (Integer.parseInt(parts[1]) - state.epochOriginZ) / grid.spacing;
                if (row < 0 || row >= grid.height || col < 0 || col >= grid.width
                    || col != Math.rint(col) || row != Math.rint(row)) return -1;
                return (int) row * grid.width + (int) col;
            }).filter(i -> i >= 0).sorted().distinct().toArray();
            return nodes.length == 0 ? null : new Trace(domain, state, flow, nodes);
        }

        private Trace(String domain, ErosionState state, FlowRouting flow, int[] nodes) {
            this.domain = domain;
            this.state = state;
            this.flow = flow;
            sites = nodes;
            samples = new CutReceipt[nodes.length];
        }

        private int x(int i) {
            return (int) Math.round(state.epochOriginX + i % state.lattice.width * state.lattice.spacing);
        }

        private int z(int i) {
            return (int) Math.round(state.epochOriginZ + i / state.lattice.width * state.lattice.spacing);
        }

        CutReceipt select(int i) {
            if (i < sites[0] || i > sites[sites.length - 1]) return null;
            int slot = Arrays.binarySearch(sites, i);
            return slot < 0 ? null : (samples[slot] = new CutReceipt());
        }

        void accept(CutReceipt cut, int i, int r, double d, double initial, double ordinary,
                    double floor, double slope, double minimum, double accepted, double kdt) {
            var key = new Key(domain, epoch, x(i), z(i), x(r), z(r), 0, d);
            cut.result = new Accepted(key, flow.area[i], state.lattice.cellArea(), state.z[r], initial,
                ordinary, floor, slope, minimum, accepted, state.alluvium == null ? 0 : state.alluvium[i],
                kdt, List.copyOf(cut.layers));
        }

        void begin(int step, float[] raw) {
            long start = StreamPowerIncision.Geology.cpu();
            epoch = step;
            Arrays.fill(samples, null);
            if (step == 1) {
                log.append("CUT_METHOD\t").append(StreamPowerIncision.CUT_TIME).append('\n');
                log.append("CUT_DOMAIN\t").append(domain).append('\n');
                for (int i : sites) log.append("CUT_RAW\t").append(x(i)).append('\t').append(z(i)).append('\t')
                    .append(raw[i]).append('\t').append(state.kRock[i]).append('\n');
            }
            coordinator += StreamPowerIncision.Geology.cpu() - start;
            stage("opening");
        }

        void stage(String name) {
            long start = StreamPowerIncision.Geology.cpu();
            for (int i : sites) {
                int r = flow.receiver[i];
                log.append("CUT_HEIGHT\t").append(epoch).append('\t').append(name).append('\t')
                    .append(x(i)).append('\t').append(z(i)).append('\t').append(state.z0[i]).append('\t')
                    .append(state.groundAt(i)).append('\t').append(state.flags[i]).append('\t')
                    .append(r < 0 ? "-" : x(r)).append('\t').append(r < 0 ? "-" : z(r)).append('\t')
                    .append(flow.area[i]).append('\n');
            }
            coordinator += StreamPowerIncision.Geology.cpu() - start;
        }

        void publish() {
            stage("commit");
            long start = StreamPowerIncision.Geology.cpu();
            for (CutReceipt cut : samples) {
                if (cut == null) continue;
                Accepted a = cut.result;
                Key k = a.key;
                String id = epoch + "\t" + k.x + "\t" + k.z + "\t";
                log.append("CUT_EDGE\t").append(id).append(k.toX).append('\t').append(k.toZ).append('\t')
                    .append(k.u1).append('\t').append(a.area).append('\t').append(a.receiver).append('\t')
                    .append(a.initial).append('\t').append(a.ordinary).append('\t').append(a.afterFloor).append('\t')
                    .append(a.afterSlope).append('\t').append(a.bankFloor).append('\t').append(a.accepted).append('\t')
                    .append(a.cover).append('\t').append(a.kdt).append('\t').append(a.volume()).append('\t')
                    .append(a.collapse()).append('\t').append(cut.remaining).append('\n');
                for (Layer l : a.layers) {
                    log.append("CUT_LAYER\t").append(id).append(l.kind).append('\t').append(l.mobile).append('\t')
                        .append(l.entry).append('\t').append(l.exit).append('\t').append(l.boundary).append('\t')
                        .append(l.k).append('\t').append(l.goal).append('\t').append(l.rate).append('\t')
                        .append(l.cover).append('\t').append(l.start).append('\t').append(l.end).append('\t')
                        .append(l.reason).append('\n');
                }
            }
            System.err.print(log);
            log.setLength(0);
            coordinator += StreamPowerIncision.Geology.cpu() - start;
            System.err.println("CUT_TRACE\t" + epoch + "\t" + coordinator);
            coordinator = 0;
        }
    }
}
