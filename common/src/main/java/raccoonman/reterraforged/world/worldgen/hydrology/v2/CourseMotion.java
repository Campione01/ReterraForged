package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Line;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** A window owns its swept ground and its abandoned loops until its rounded course passes both banks and the other arms. */
final class CourseMotion {
    record Trace(CourseLog log, int[] swept, List<Planform.Cutoff> cuts, double[] widths, float[] left, float[] right,
                 double[] bankArc) {
        Trace(CourseLog log, int[] swept, List<Planform.Cutoff> cuts, double[] widths, float[] left, float[] right) {
            this(log, swept, cuts, widths, left, right, null);
        }
    }

    Trace trace() {
        int[] swept = new int[land.swept.size];
        int q = 0;
        for (int key : land.swept.keys) if (key != 0) swept[q++] = key - 1;
        float[] left = new float[result.line[X].length], right = new float[left.length];
        for (int i = 0; i < left.length; i++) spare(i, station[i], left, right);
        return new Trace(land.log, swept, result.cutoffs, result.relictWidths, left, right, bankArc);
    }

    private void spare(int i, int q, float[] left, float[] right) {
        land.log.floor(i, land, q);
        double offset = land.across(q, result.line[X][i], result.line[Z][i]);
        left[i] = (float) Math.max(0, land.freeLeft[q] + offset);
        right[i] = (float) Math.max(0, land.freeRight[q] - offset);
    }

    interface Banks {
        Refusal check(int valley, double[][] rows, int i);
    }

    record Window(int a, int b, double[][] rows, int[] valley) {}
    record Failure(int at, int other, String reason) {}

    private final CourseLand land;
    private final Banks banks;
    private final PlanformStream stream;
    private final Planform.StreamResult result = new Planform.StreamResult();
    private CourseArms arms;
    private TrialRoom room;
    private double[] bankArc;
    private int[] station;

    CourseMotion(int river, int seed, CourseLand land, double[][] start, PlanformGeometry.MeshBuffer buffer, Banks banks) {
        this.land = land;
        this.banks = banks;
        stream = new PlanformStream(land, river, seed, start, buffer);
    }

    Planform.StreamResult move() {
        result.line = stream.d;
        boolean prepared = stream.prepare();
        if (!prepared) return result;
        stream.evolve();
        var lines = List.copyOf(stream.lines);
        var cuts = List.copyOf(stream.res.cutoffs);
        result.windows = lines.size();
        arms = new CourseArms(land.rules, stream.d, stream.arc);
        room = new TrialRoom(land, stream.arc);
        for (Line l : lines) {
            room.changes.clear();
            land.log.window(l.refWidth, stream.arc[l.b] - stream.arc[l.a]);
            settle(l, cuts, true);
        }
        if (!arms.accepted.isEmpty()) {
            result.line = assemble(stream.d, arms.accepted);
            result.evolved = true;
        }
        return result;
    }

    private void settle(Line l, List<Planform.Cutoff> cuts, boolean whole) {
        double length = stream.arc[l.b] - stream.arc[l.a];
        double groupWidth = l.refWidth;
        for (int attempt = 0; ; attempt++) {
            Window window = rounded(l, stream.d, stream.axis, cuts);
            Failure failure = check(window, l.cut, length);
            if (failure == null) {
                for (var cut : cuts) {
                    if (cut.loopT[0] < l.a || cut.loopT[0] >= l.b) continue;
                    cut.index = result.cutoffs.size();
                    result.cutoffs.add(cut);
                    land.log.cutoff(cut, land);
                }
                land.leave(List.of(l), stream.w0, result);
                return;
            }
            if (!whole || attempt == 2 || failure.at < 0) {
                if (whole) {
                    int centre = failure.at < 0 ? ChannelNetwork.atOrAfter(stream.arc, stream.arc[l.a] + 0.5 * length)
                        : window.valley[failure.at];
                    split(l, centre, failure.reason);
                } else {
                    room.restore(l.a, l.b);
                    land.log.refused(groupWidth, length, failure.reason, false, false);
                    result.keptAsDrawn++;
                }
                return;
            }
            land.log.refused(groupWidth, length, failure.reason, true, false);
            int changed = room.changes.size();
            room.narrow(window, failure.at);
            for (int i = failure.at + 1; i + 1 < window.valley.length; i++) {
                if (banks.check(window.valley[i], window.rows, i) != null) room.narrow(window, i);
            }
            if (failure.other >= 0) room.narrow(window, failure.other);
            // A single window with unchanged banks would start from the same mesh against the same fixed line.
            if (changed == room.changes.size() && stream.lines.size() == 1 && stream.lines.getFirst() == l) continue;
            l = again(l.a, l.b, groupWidth);
            cuts = stream.res.cutoffs;
        }
    }

    void finish(int seed, CourseLine.Ground ground, boolean shore, java.util.function.Supplier<double[][]> ordinary) {
        int n = result.line[X].length;
        bankArc = ChannelNetwork.arc(result.line);
        station = new int[n];
        var fixed = new BitSet(n);
        int i = 0, q = 0;
        if (arms != null) for (Window w : arms.accepted) {
            while (q < w.a) station[i++] = q++;
            int last = i + w.valley.length - 1;
            // The bend and both shoulders stay together, including any neck and its abandoned channel.
            double gained = bankArc[last] - bankArc[i] - (stream.arc[w.b] - stream.arc[w.a]);
            boolean loop = false;
            for (var cut : result.cutoffs) if (cut.loopT[0] >= w.a && cut.loopT[0] < w.b) loop = true;
            if (loop) fixed.set(i, last + 1);
            else if (gained > 0.08 * (stream.arc[w.b] - stream.arc[w.a])) {
                double broadest = 0;
                for (int j = i; j <= last; j++) broadest = Math.max(broadest, result.line[BASE_WIDTH][j]);
                if (broadest >= 24) fixed.set(i, last + 1);
                else preserveBends(i, last, fixed);
            }
            for (int k = 0; i < last; k++) station[i++] = w.valley[k];
            q = w.b;
        }
        while (i < n) station[i++] = q++;
        for (i = 0; i < n; i++) if (land.pinned(station[i])) fixed.set(i);
        arms = null;
        room = null;
        stream.lines.clear();
        new CourseSwing(land, ground, banks, result.line, station, fixed, bankArc).shape(seed, shore);
        CourseCorners.restore(land, banks, result.line, station, fixed, ordinary);
        result.evolved = true;
    }

    private void preserveBends(int first, int last, BitSet fixed) {
        double[][] rows = result.line;
        for (int j = first; j <= last; j++) {
            double radius = 5 * rows[BASE_WIDTH][j];
            int a = Math.max(first, ChannelNetwork.atOrBefore(bankArc, bankArc[j] - radius));
            int b = Math.min(last, ChannelNetwork.atOrAfter(bankArc, bankArc[j] + radius));
            double dx = rows[X][b] - rows[X][a], dz = rows[Z][b] - rows[Z][a];
            if (bankArc[b] - bankArc[a] >= 1.18 * Math.sqrt(dx * dx + dz * dz)) fixed.set(j);
        }
    }

    private Line again(int a, int b, double groupWidth) {
        stream.lines.clear();
        stream.res.cutoffs.clear();
        Line line = stream.mesh(a, b, groupWidth);
        stream.lines.add(line);
        stream.evolve();
        return line;
    }

    private void split(Line l, int centre, String reason) {
        double half = 0.5 * stream.np.meanderWavelengthWidths * stream.w0[centre];
        int upper = Math.max(l.a, ChannelNetwork.atOrBefore(stream.arc, stream.arc[centre] - half));
        int lower = Math.min(l.b, ChannelNetwork.atOrAfter(stream.arc, stream.arc[centre] + half));
        if (upper <= l.a + 1) upper = l.a;
        if (lower >= l.b - 1) lower = l.b;
        room.restore(upper, lower);
        land.log.refused(l.refWidth, stream.arc[lower] - stream.arc[upper], reason, false, true);
        result.keptAsDrawn++;
        if (upper > l.a + 1) settle(again(l.a, upper, l.refWidth), stream.res.cutoffs, false);
        if (lower < l.b - 1) settle(again(lower, l.b, l.refWidth), stream.res.cutoffs, false);
    }

    /** Only the short strips a retry narrows need saving. Two arms or attempts may narrow the same strip. */
    static final class TrialRoom {
        private record Change(double[] side, int from, double[] before) {}
        private final List<Change> changes = new ArrayList<>();
        private final CourseLand land;
        private final double[] arc;

        TrialRoom(CourseLand land, double[] arc) {
            this.land = land;
            this.arc = arc;
        }

        void narrow(Window window, int at) {
            int v = window.valley[at];
            double offset = land.across(v, window.rows[X][at], window.rows[Z][at]);
            double[] limit = offset >= 0 ? land.freeRight : land.freeLeft;
            double reach = land.width(v), room = Math.max(0, Math.abs(offset) - 0.5 * reach);
            int from = Math.max(window.a + 1, ChannelNetwork.atOrAfter(arc, arc[v] - reach));
            int end = Math.min(window.b, ChannelNetwork.atOrBefore(arc, arc[v] + reach) + 1);
            while (from < end && limit[from] <= room) from++;
            while (from < end && limit[end - 1] <= room) end--;
            if (from >= end) return;
            changes.add(new Change(limit, from, Arrays.copyOfRange(limit, from, end)));
            for (int q = from; q < end; q++) limit[q] = Math.min(limit[q], room);
        }

        void restore(int a, int b) {
            for (int i = changes.size() - 1; i >= 0; i--) {
                var change = changes.get(i);
                int from = Math.max(a, change.from), end = Math.min(b + 1, change.from + change.before.length);
                if (from < end) System.arraycopy(change.before, from - change.from, change.side, from, end - from);
            }
        }
    }

    private Failure check(Window window, boolean cut, double before) {
        double[][] rows = window.rows;
        double[] arc = ChannelNetwork.arc(rows);
        double after = arc[arc.length - 1];
        if (after > 3 * before) return new Failure(-1, -1, "long");
        for (int i = 1; i + 1 < arc.length; i++) {
            var refusal = banks.check(window.valley[i], rows, i);
            if (refusal != null) return new Failure(i, -1, refusal.name());
        }
        // Compare rounded lines at the same resolution. The initial mesh already omits the fine swing.
        if (!cut && after < before) {
            var start = stream.mesh(window.a, window.b, stream.w0[(window.a + window.b) >>> 1]);
            double[] initial = ChannelNetwork.arc(rounded(start, stream.d, stream.axis, List.of()).rows);
            if (after < initial[initial.length - 1]) return new Failure(-1, -1, "short");
        }
        var conflict = arms.place(window, arc);
        if (conflict == null) return null;
        return new Failure(conflict.at(), conflict.other(), conflict.crossing() ? "crossing" : "arms");
    }

    private static int steps(Line l, int i) {
        double dx = l.x[i + 1] - l.x[i], dz = l.z[i + 1] - l.z[i];
        double step = CourseRules.stationStep(Math.min(l.wv[i], l.wv[i + 1]));
        return Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / step));
    }

    /** Water follows the valley. Depth and the other attributes travel with the moving vertex. */
    static Window rounded(Line l, double[][] d, double[][] axis, List<Planform.Cutoff> cuts) {
        int m = l.m, count = 1;
        for (int i = 0; i + 1 < m; i++) count += steps(l, i);
        double[][] rows = new double[d.length][count];
        int[] valley = new int[count];
        double[] point = new double[2];
        for (int r = 0; r < rows.length; r++) {
            rows[r][0] = d[r][l.a];
            rows[r][count - 1] = d[r][l.b];
        }
        valley[0] = l.a;
        valley[count - 1] = l.b;
        for (int i = 0, q = 1; i + 1 < m; i++) {
            int parts = steps(l, i);
            for (int k = 1; k <= parts && q < count - 1; k++, q++) {
                double u = (double) k / parts;
                PlanformGeometry.rounded(l.x, l.z, m, i, u, 2 * l.x[0] - l.x[1], 2 * l.z[0] - l.z[1],
                    2 * l.x[m - 1] - l.x[m - 2], 2 * l.z[m - 1] - l.z[m - 2], point);
                double t = l.t[i] + u * (l.t[i + 1] - l.t[i]);
                rows[X][q] = point[0];
                rows[Z][q] = point[1];
                int v = u < 0.5 ? l.v[i] : l.v[i + 1];
                valley[q] = PlanformStream.nearest(axis, l, v, point[0], point[1]);
                rows[WATER][q] = Math.min(rows[WATER][q - 1], l.lv[i] + u * (l.lv[i + 1] - l.lv[i]));
                rows[BED][q] = rows[WATER][q] - (Planform.lerp(d[WATER], t) - Planform.lerp(d[BED], t));
                rows[WIDTH][q] = Planform.lerp(d[WIDTH], t);
                rows[BASE_WIDTH][q] = Planform.lerp(d[BASE_WIDTH], t);
                rows[PARAM][q] = Planform.lerp(d[PARAM], l.cut ? acrossCuts(t, cuts) : t);
            }
        }
        return new Window(l.a, l.b, rows, valley);
    }

    private static double acrossCuts(double t, List<Planform.Cutoff> cuts) {
        for (var cut : cuts) {
            double a = cut.loopT[0], b = cut.loopT[cut.loopT.length - 1];
            if (t <= a || t >= b) continue;
            // Keep the order of samples within the shortcut, but skip the node stations on the abandoned loop.
            double u = (t - a) / (b - a);
            double edge = Math.min(0.25, 0.25 * (b - a));
            t = u < 0.5 ? a + 2 * edge * u : b - 2 * edge * (1 - u);
        }
        return t;
    }

    static double[][] assemble(double[][] start, List<Window> windows) {
        int n = start[0].length;
        for (var window : windows) n += window.rows[0].length - 1 - (window.b - window.a);
        double[][] out = new double[start.length][n];
        for (int r = 0; r < out.length; r++) {
            int q = 0, cursor = 0;
            for (var window : windows) {
                int fixed = window.a - cursor;
                System.arraycopy(start[r], cursor, out[r], q, fixed);
                q += fixed;
                int moving = window.rows[r].length - 1;
                System.arraycopy(window.rows[r], 0, out[r], q, moving);
                q += moving;
                cursor = window.b;
            }
            System.arraycopy(start[r], cursor, out[r], q, n - q);
        }
        return out;
    }

    static int[] remap(double[] before, int[] index, double[] after) {
        int[] moved = Arrays.copyOf(index, index.length);
        for (int i = 0, q = 0; i < index.length; i++) {
            while (q + 1 < after.length && after[q] < before[index[i]]) q++;
            moved[i] = q;
        }
        return moved;
    }
}
