package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Valley;

/** Labels the final reach using physical local sections and stamped history. */
final class ValleyClassification {
    private ValleyClassification() {}

    record Station(double arc, double x, double z, double bed, double rockIncision, double cover,
                   double hardness, double resistance, double fullWidth, double floorWidth) {}

    /** Only a committed earlier move on the inherited route can supply incision lineage. */
    record Lineage(long reach, long basin, long phaseKey, int earlierEpoch, int laterEpoch, double earlierSinuosity,
                   boolean earlierMoved, double laterIncision, boolean inherited) {
        Lineage(long reach, long basin, long phaseKey, int earlierEpoch, int laterEpoch, double earlierSinuosity,
                double earlierMovement, double laterIncision, boolean inherited) {
            this(reach, basin, phaseKey, earlierEpoch, laterEpoch, earlierSinuosity,
                Double.isFinite(earlierMovement) && earlierMovement > 0, laterIncision, inherited);
        }

        private boolean demonstratesIncision(long reach, long basin) {
            return this.reach == reach && this.basin == basin && phaseKey >= 0 && earlierEpoch > 0
                && laterEpoch > earlierEpoch && Double.isFinite(earlierSinuosity) && earlierSinuosity >= 1.08
                && earlierMoved
                && Double.isFinite(laterIncision) && laterIncision >= 8 && inherited;
        }
    }

    record LineageSpan(double start, double end, Lineage lineage) {}

    /** The owner splits this at basin, event and divide boundaries before classification. */
    record Reach(long id, long basin, double latticeSpacing, List<Station> stations, Lineage lineage,
                 List<LineageSpan> lineageSpans) {
        Reach(long id, long basin, double latticeSpacing, List<Station> stations, Lineage lineage) {
            this(id, basin, latticeSpacing, stations, lineage, List.of());
        }
    }

    record Evidence(double start, double end, double slope, double incision, double hardness, double resistance,
                    double cover, double width, double floor, double sinuosity) {}

    record Window(Evidence measured, Valley kind) {}

    static final class Runs {
        private final long reach, basin;
        private final double[] breaks;
        private final byte[] classes;
        private final List<Window> measured;

        private Runs(long reach, long basin, double[] breaks, byte[] classes, List<Window> measured) {
            this.reach = reach;
            this.basin = basin;
            this.breaks = breaks;
            this.classes = classes;
            this.measured = List.copyOf(measured);
        }

        long reach() { return reach; }
        long basin() { return basin; }
        int size() { return classes.length; }
        double start(int run) { return breaks[run]; }
        double end(int run) { return breaks[run + 1]; }
        byte code(int run) { return classes[run]; }
        List<Window> measured() { return measured; }
    }

    static Runs compile(Reach reach, SolveControl control) {
        validate(reach);
        var s = reach.stations;
        double first = s.getFirst().arc, last = s.getLast().arc;
        double minLength = 2 * reach.latticeSpacing;
        var windows = new ArrayList<Window>();
        double start = first;
        while (last - start >= minLength) {
            control.check();
            double width = bankfull(s, start);
            double end = Math.min(last, start + Math.max(minLength, 4 * width));
            if (last - end < minLength) end = last;
            if (end <= start) throw new IllegalArgumentException("Valley window is below arc precision");
            Evidence e = measure(s, start, end);
            windows.add(new Window(e, classify(reach, e)));
            start = end;
        }
        if (windows.isEmpty()) return new Runs(reach.id, reach.basin, new double[0], new byte[0], windows);

        double[] breaks = new double[windows.size() + 1];
        byte[] classes = new byte[windows.size()];
        int n = 0;
        for (int i = 0; i < windows.size(); i++) {
            Valley kind = windows.get(i).kind;
            if (i > 0 && i + 1 < windows.size() && kind != Valley.INCISED_MEANDER) {
                Valley before = windows.get(i - 1).kind;
                if (before != Valley.INCISED_MEANDER && before == windows.get(i + 1).kind) kind = before;
            }
            if (n > 0 && classes[n - 1] == kind.code) continue;
            breaks[n] = windows.get(i).measured.start;
            classes[n++] = (byte) kind.code;
        }
        breaks[n] = windows.getLast().measured.end;
        return new Runs(reach.id, reach.basin, Arrays.copyOf(breaks, n + 1), Arrays.copyOf(classes, n), windows);
    }

    private static Valley classify(Reach r, Evidence e) {
        if (e.width >= 8 && e.incision >= 8 && hasIncision(r, e)) {
            return Valley.INCISED_MEANDER;
        }
        if (e.hardness >= .6 && e.incision >= Math.max(8, e.width) && e.floor <= 2 * e.width) {
            return Valley.CANYON;
        }
        if (e.slope <= .02 && e.cover >= 1 && e.resistance <= .6 && e.floor >= 3 * e.width) {
            return Valley.ALLUVIAL_VALLEY;
        }
        return Valley.V_VALLEY;
    }

    private static boolean hasIncision(Reach r, Evidence e) {
        if (r.lineage != null && r.lineage.demonstratesIncision(r.id, r.basin)) return true;
        double centre = e.start + 0.5 * (e.end - e.start);
        for (var span : r.lineageSpans) {
            if (span.start <= centre && centre < span.end && span.lineage.demonstratesIncision(r.id, r.basin)) return true;
        }
        return false;
    }

    private static Evidence measure(List<Station> s, double start, double end) {
        double[] cut = new double[9], hard = new double[9], cover = new double[9], bank = new double[9];
        double[] width = new double[9], floor = new double[9];
        for (int i = 0; i < 9; i++) {
            double t = start + (end - start) * (i / 8.0);
            int p = bracket(s, t);
            Station a = s.get(p), b = s.get(p + 1);
            double f = (t - a.arc) / (b.arc - a.arc);
            cut[i] = between(a.rockIncision, b.rockIncision, f);
            hard[i] = between(a.hardness, b.hardness, f);
            cover[i] = between(a.cover, b.cover, f);
            bank[i] = between(a.resistance, b.resistance, f);
            width[i] = between(a.fullWidth, b.fullWidth, f);
            floor[i] = between(a.floorWidth, b.floorWidth, f);
        }
        int first = bracket(s, start), last = bracket(s, end);
        Station a = s.get(first), b = s.get(first + 1), c = s.get(last), d = s.get(last + 1);
        double f = (start - a.arc) / (b.arc - a.arc), g = (end - c.arc) / (d.arc - c.arc);
        double slope = Math.abs(between(a.bed, b.bed, f) - between(c.bed, d.bed, g)) / (end - start);
        double chord = Math.hypot(between(a.x, b.x, f) - between(c.x, d.x, g),
                                 between(a.z, b.z, f) - between(c.z, d.z, g));
        return new Evidence(start, end, slope, median(cut), median(hard), median(bank), median(cover), median(width),
            median(floor), chord > 0 ? (end - start) / chord : Double.POSITIVE_INFINITY);
    }

    private static double bankfull(List<Station> s, double at) {
        int p = bracket(s, at);
        Station a = s.get(p), b = s.get(p + 1);
        return between(a.fullWidth, b.fullWidth, (at - a.arc) / (b.arc - a.arc));
    }

    private static int bracket(List<Station> s, double arc) {
        int lo = 0, hi = s.size() - 1;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (s.get(mid).arc <= arc) lo = mid;
            else hi = mid;
        }
        return lo;
    }

    private static double median(double[] values) {
        Arrays.sort(values);
        return values[values.length / 2];
    }

    private static double between(double a, double b, double f) { return a + f * (b - a); }

    private static void validate(Reach r) {
        if (r.id < 0 || r.basin < 0 || !Double.isFinite(2 * r.latticeSpacing) || r.latticeSpacing <= 0
                || r.stations.size() < 2) {
            throw new IllegalArgumentException("Valley reach shape");
        }
        double previous = Double.NEGATIVE_INFINITY;
        for (Station s : r.stations) {
            if (!Double.isFinite(s.arc) || s.arc < 0 || s.arc <= previous || !Double.isFinite(s.x)
                    || !Double.isFinite(s.z) || !Double.isFinite(s.bed) || !nonnegative(s.rockIncision)
                    || !nonnegative(s.cover) || !unit(s.hardness) || !unit(s.resistance)
                    || !Double.isFinite(4 * s.fullWidth) || s.fullWidth <= 0 || !nonnegative(s.floorWidth)) {
                throw new IllegalArgumentException("Invalid valley section");
            }
            previous = s.arc;
        }
    }

    private static boolean nonnegative(double v) { return Double.isFinite(v) && v >= 0; }
    private static boolean unit(double v) { return v >= 0 && v <= 1; }
}

