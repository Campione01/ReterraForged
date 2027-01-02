package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;

/** Closed loops on the finished network. Keep the longer water where a river has cut off neighbouring bends. */
final class CourseOxbows {
    private static final double LAND = 4, OPEN = 4;
    /** Narrowest open water, clear of what the thinning of the stored line may take from {@link LoopSilt#OPEN}. */
    private static final double NECK = 3;
    /** Share of the bed that sand takes from a straight stretch by the time the loop is lost. */
    private static final double FILLED = 0.8;
    private final CourseRules rules;
    private final CourseLine.Ground ground;
    private final Planform.Parameters p = new Planform.Parameters();
    private record Band(double[] x, double[] z, double[] width) {}
    private final CourseNeighbours joined;
    private final List<Band> sources = new ArrayList<>();
    private final List<Band> extra = new ArrayList<>();
    private final PlanformGeometry.Grid claims = new PlanformGeometry.Grid(64, 64);
    private final CourseMouthIndex mouths;
    private double growth;
    private final List<Planform.Relict> found = new ArrayList<>();
    /** @param rivers width of the river at each point of the line when it still ran there */
    private record Loop(Planform.Relict line, double oldWidth, double crown, double[] rivers) {}
    private final List<Loop> loops = new ArrayList<>();

    CourseOxbows(CourseRules rules, CourseLine.Ground ground, CourseNeighbours joined) {
        this(rules, ground, joined, 1);
    }

    private CourseOxbows(CourseRules rules, CourseLine.Ground ground, CourseNeighbours joined, int rivers) {
        mouths = new CourseMouthIndex(rivers);
        this.rules = rules;
        this.ground = ground;
        this.joined = joined;
    }

    static void finish(ChannelNetwork network, CourseLine.Drawn[] drawn, CourseRules rules, CourseLine.Ground ground,
                       CourseNeighbours joined) {
        if (network.cutoffs.isEmpty()) return;
        var pools = new CourseOxbows(rules, ground, joined, network.streams.size());
        for (var s : network.streams) {
            boolean ocean = s.nodes.length > 0 && network.reaches.get(s.reaches[s.reaches.length - 1]).oceanMouth;
            pools.add(s.x, s.z, s.width, ocean);
        }
        pools.loops(network.cutoffs, k -> drawn[k].trace().widths());
        if (RiverCourses.METRICS) pools.report();
        network.relicts.addAll(pools.found);
    }

    void loops(List<Planform.Cutoff> cuts, IntFunction<double[]> widths) {
        var order = new ArrayList<>(cuts);
        order.sort(Comparator.comparingInt((Planform.Cutoff c) -> c.iteration).reversed()
            .thenComparing((a, b) -> Arrays.compare(a.loopX, b.loopX))
            .thenComparing((a, b) -> Arrays.compare(a.loopZ, b.loopZ))
            .thenComparing((a, b) -> Arrays.compare(sources.get(a.stream).x, sources.get(b.stream).x))
            .thenComparing((a, b) -> Arrays.compare(sources.get(a.stream).z, sources.get(b.stream).z))
            .thenComparing((a, b) -> Arrays.compare(sources.get(a.stream).width, sources.get(b.stream).width))
            .thenComparing((a, b) -> Arrays.compare(a.loopT, b.loopT))
            .thenComparing((a, b) -> Arrays.compare(widths.apply(a.stream), widths.apply(b.stream))));
        for (var cut : order) collect(cut, widths.apply(cut.stream));
        publish();
    }

    void add(double[] x, double[] z, double[] width, boolean ocean) {
        var band = new Band(x, z, width);
        int river = sources.size();
        sources.add(band);
        if (joined == null) claim(band);
        else growth = Math.max(growth, joined.growth(river, x, z, width, rules));
        if (ocean) {
            int end = x.length - 1;
            mouths.add(x[end], z[end]);
        }
    }

    /** The joined index already holds the rivers. Only new water and mouth exclusions need mutable cells. */
    private void claim(Band band) {
        int id = extra.size();
        extra.add(band);
        for (int q = 0; q + 1 < band.x.length; q++) {
            double r = rules.halfWidth(Math.max(band.width[q], band.width[q + 1]));
            claims.addSegment(Math.min(band.x[q], band.x[q + 1]) - r, Math.min(band.z[q], band.z[q + 1]) - r,
                Math.max(band.x[q], band.x[q + 1]) + r, Math.max(band.z[q], band.z[q + 1]) + r, id, q);
        }
    }

    List<Planform.Relict> channels() { return found; }

    void loop(Planform.Cutoff cut, double[] widths) {
        collect(cut, widths);
        publish();
    }

    private void collect(Planform.Cutoff cut, double[] widths) {
        double age = (double) (p.iterations - cut.iteration) / p.iterations;
        double fill = age / p.relictLife;
        if (fill >= 1) return;
        var loop = rounded(cut, widths);
        double[] x = loop[0], z = loop[1], arc = ChannelNetwork.arc(loop);
        int from = 0;
        while (from < x.length) {
            while (from < x.length && !free(x[from], z[from], loop[2][from], age)) from++;
            int end = from;
            while (end < x.length && free(x[end], z[end], loop[2][end], age)) end++;
            if (end > from + 1) {
                double length = arc[end - 1] - arc[from];
                if (length >= OPEN) crescent(cut, loop, arc, from, end, age, fill);
            }
            from = end + 1;
        }
    }

    private static double[][] rounded(Planform.Cutoff cut, double[] widths) {
        double[] x = cut.loopX, z = cut.loopZ, t = cut.loopT;
        int last = x.length - 1;
        double[] point = new double[2];
        var dense = new PlanformGeometry.Rows();
        dense.add(x[0], z[0], Planform.lerp(widths, t[0]), 0, 0, 0);
        for (int i = 0; i < last; i++) {
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i])));
            for (int k = 1; k <= steps; k++) {
                double u = (double) k / steps;
                PlanformGeometry.rounded(x, z, x.length, i, u, 2 * x[0] - x[1], 2 * z[0] - z[1],
                    2 * x[last] - x[last - 1], 2 * z[last] - z[last - 1], point);
                dense.add(point[0], point[1], Planform.lerp(widths, t[i] + u * (t[i + 1] - t[i])), 0, 0, 0);
            }
        }
        return new double[][] {Arrays.copyOf(dense.v[0], dense.m), Arrays.copyOf(dense.v[1], dense.m), Arrays.copyOf(dense.v[2], dense.m)};
    }

    private double crown(double width, double age) {
        return width * (0.55 - 0.20 * age / p.relictLife);
    }

    boolean free(double x, double z, double width, double age) {
        return clear(x, z, crown(width, age));
    }

    private boolean clear(double x, double z, double span) {
        if (ground.refusal(x, z) != null) return false;
        // Allow for both stored chords and half a sample either side of the clearance query.
        double need = rules.halfWidth(span) + LAND + 2 * ChannelVectors.THIN_MARGIN + 0.5;
        if (mouths.covers(x, z, need)) return false;
        if (joined != null && joined.anyWater(x, z, need + growth,
            (river, q) -> touches(sources.get(river), q, x, z, need))) return false;
        int x0 = claims.cellOf(x - need), x1 = claims.cellOf(x + need);
        int z0 = claims.cellOf(z - need), z1 = claims.cellOf(z + need);
        for (int cz = z0; cz <= z1; cz++) for (int cx = x0; cx <= x1; cx++) {
            for (int e = claims.first(cx, cz); e >= 0; e = claims.next[e]) {
                if (claims.cx[e] != cx || claims.cz[e] != cz) continue;
                int id = claims.line[e], q = claims.index[e];
                if (touches(extra.get(id), q, x, z, need)) return false;
            }
        }
        return true;
    }

    private boolean touches(Band band, int q, double x, double z, double need) {
        double dx = band.x[q + 1] - band.x[q], dz = band.z[q + 1] - band.z[q], squared = dx * dx + dz * dz;
        double u = x - band.x[q], v = z - band.z[q];
        double t = squared == 0 ? 0 : ChannelNetwork.clamp01((u * dx + v * dz) / squared);
        double gap = need + rules.halfWidth(band.width[q] + t * (band.width[q + 1] - band.width[q]));
        u -= t * dx;
        v -= t * dz;
        return u * u + v * v < gap * gap;
    }

    private void crescent(Planform.Cutoff cut, double[][] loop, double[] arc, int first, int end, double age, double fill) {
        double length = arc[end - 1] - arc[first];
        double oldWidth = ChannelNetwork.valueAt(loop[2], arc, arc[first] + 0.5 * length);
        double crown = crown(oldWidth, age);
        var r = new Planform.Relict();
        r.stream = cut.stream;
        r.cutoff = cut.index;
        r.age = age;
        r.fill = fill;
        r.level = cut.level;
        r.x = Arrays.copyOfRange(loop[0], first, end);
        r.z = Arrays.copyOfRange(loop[1], first, end);
        r.width = new double[end - first];
        r.depth = new double[end - first];
        r.length = length;
        for (int i = first; i < end; i++) {
            double along = (arc[i] - arc[first]) / length;
            double taper = Planform.smooth(4 * Math.min(along, 1 - along));
            r.width[i - first] = Math.min(OPEN, crown) + Math.max(0, crown - OPEN) * taper;
        }
        double chord = Math.hypot(r.x[r.x.length - 1] - r.x[0], r.z[r.z.length - 1] - r.z[0]);
        r.kind = crown >= OPEN && length >= 6 * crown && length > p.neckArcRatio * chord && inside(r, arc, first, crown)
            ? Planform.OXBOW : Planform.WETLAND;
        loops.add(new Loop(r, oldWidth, crown, Arrays.copyOfRange(loop[2], first, end)));
    }

    /** A turn around a tongue of land one crown wide traces at least a semicircle of radius
     * one crown. Compare the inner edges across the return, not neighbouring samples on one bank. */
    private static boolean inside(Planform.Relict r, double[] arc, int first, double crown) {
        for (int i = 0; i < r.x.length; i++) {
            for (int j = r.x.length - 1; j > i && arc[first + j] - arc[first + i] >= Math.PI * crown; j--) {
                double need = crown + 0.5 * (r.width[i] + r.width[j]);
                double dx = r.x[j] - r.x[i], dz = r.z[j] - r.z[i];
                if (dx * dx + dz * dz < need * need) return false;
            }
        }
        return true;
    }

    private static boolean near(Loop a, Loop b) {
        var x = a.line;
        var y = b.line;
        if (x.stream != y.stream) return false;
        double reach = 3 * Math.max(a.oldWidth, b.oldWidth);
        if (Math.hypot(x.x[0] - y.x[0], x.z[0] - y.z[0]) > x.length + y.length + reach) return false;
        for (int i = 0; i < x.x.length; i++) {
            for (int j = 1; j < y.x.length; j++) {
                if (ShoreCurve.distance(x.x[i], x.z[i], y.x[j - 1], y.z[j - 1], y.x[j], y.z[j]) < reach) return true;
            }
        }
        return false;
    }

    private void publish() {
        // Decide which of a river's close bends survives using the usable length, after clipping at live water.
        var open = new ArrayList<Loop>();
        for (var loop : loops) {
            var r = loop.line;
            if (r.kind != Planform.OXBOW) continue;
            for (int i = 0; i < r.depth.length; i++) r.depth[i] = WidthLaw.coefficientDepth(rules.network, r.width[i]);
            double rim = CourseRim.lowest(List.of(r), rules, ground, LAND);
            if (Double.isFinite(rim) && rim > ground.seaLevel()) {
                r.level = Math.max(ground.seaLevel(), rim - 1);
                open.add(loop);
            } else r.kind = Planform.WETLAND;
        }
        open.sort(Comparator.comparingDouble((Loop l) -> l.line.length).reversed());
        for (int i = 0; i < open.size(); i++) {
            var longer = open.get(i);
            if (longer.line.kind != Planform.OXBOW) continue;
            for (int j = i + 1; j < open.size(); j++) {
                var shorter = open.get(j);
                if (near(shorter, longer)) shorter.line.kind = Planform.WETLAND;
            }
        }
        // At an actual overlap between rivers, age and then geometry still decide.
        for (var loop : loops) {
            var r = loop.line;
            if (r.kind == Planform.WETLAND) Arrays.fill(r.depth, 0);
            else {
                if (!clear(r)) continue;
                claim(new Band(r.x, r.z, r.width));
                silt(loop);
            }
            found.add(r);
        }
    }

    /**
     * Narrows the water to what the age of the loop has left open, always inside the bed that the checks have accepted. Sand closes
     * both mouths first, the upper one faster. Then it fills the shallow stretches between two bends, while the deep water along the
     * outer bank of a bend stays longest. A width below {@link LoopSilt#OPEN} is closed ground, 0 where it has reached the old bank.
     */
    private void silt(Loop loop) {
        var r = loop.line;
        double[] x = r.x, z = r.z, bed = r.width, arc = ChannelNetwork.arc(new double[][] {x, z});
        int n = x.length;
        double length = arc[n - 1], unit = loop.oldWidth;
        double upper = plug(r, 0, 1.3 * unit, length), lower = plug(r, n - 1, unit, length);
        double upperRun = run(r, 0, unit), lowerRun = run(r, n - 1, unit);
        r.x = new double[n];
        r.z = new double[n];
        r.width = new double[n];
        for (int i = 0, a = 0, b = 0; i < n; i++) {
            while (arc[i] - arc[a] > unit) a++;
            while (b < n - 1 && arc[b] - arc[i] < unit) b++;
            double ux = x[i] - x[a], uz = z[i] - z[a], vx = x[b] - x[i], vz = z[b] - z[i];
            double turn = Math.atan2(ux * vz - uz * vx, ux * vx + uz * vz);
            // Full where the bend is as tight as three widths.
            double bend = Planform.smooth(Math.abs(turn) * 3);
            double open = Math.max(NECK, Math.min(bed[i], crown(loop.rivers[i], r.age)) * (1 - FILLED * r.fill * (1 - bend)));
            boolean first = arc[i] - upper < length - lower - arc[i];
            double inside = first ? arc[i] - upper : length - lower - arc[i];
            double width = inside < 0 ? NECK * Math.max(0, 1 + inside / (first ? upper : lower))
                : NECK + (open - NECK) * Planform.smooth(inside / (first ? upperRun : lowerRun));
            // The sand lies along the inner bank.
            double chord = Math.hypot(x[b] - x[a], z[b] - z[a]);
            double shift = chord == 0 ? 0 : Math.signum(turn) * bend * 0.5 * (bed[i] - width) / chord;
            r.x[i] = x[i] + shift * (z[b] - z[a]);
            r.z[i] = z[i] - shift * (x[b] - x[a]);
            r.width[i] = width;
            r.depth[i] = WidthLaw.coefficientDepth(rules.network, Math.max(NECK, width));
        }
    }

    private static double plug(Planform.Relict r, int tip, double unit, double length) {
        return Math.min(0.2 * length, unit * (0.4 + 2.4 * r.fill) * (0.7 + 0.6 * ValueNoise.at(11, r.x[tip], r.z[tip])));
    }

    private static double run(Planform.Relict r, int tip, double unit) {
        return unit * (0.6 + 3 * r.fill * (0.6 + 0.8 * ValueNoise.at(13, r.x[tip], r.z[tip])));
    }

    private boolean clear(Planform.Relict r) {
        for (int i = 0; i < r.x.length; i++) if (!clear(r.x[i], r.z[i], r.width[i])) return false;
        return true;
    }

    private void report() {
        int open = 0;
        var ratios = new java.util.StringJoiner(",", "[", "]");
        for (var loop : loops) {
            if (loop.line.kind != Planform.OXBOW || !found.contains(loop.line)) continue;
            open++;
            ratios.add(String.format(java.util.Locale.ROOT, "%.2f/%.2f", loop.crown, loop.oldWidth));
        }
        System.err.println("RTF_OXBOWS open=" + open + " hollow=" + (found.size() - open) + " crown/river=" + ratios);
    }

}
