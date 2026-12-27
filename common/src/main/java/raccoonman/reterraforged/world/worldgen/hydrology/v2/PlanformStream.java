package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.hermite;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.menger;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.rounded;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.segmentsCross;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.spline;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Line;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.MeshBuffer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Rows;

/**
 * The planform evolution of one stream (see {@link Planform}). The drawn line is cut into active windows between fixed
 * anchors; outside the windows every vertex is handed on as it came. Inside a window the line is a coarse polyline (about
 * one width between vertices) whose vertices carry their position along the drawn line (t, a fractional vertex index), so
 * that area and node position follow a vertex wherever it moves, and their position along the valley (v, the nearest vertex
 * of the unmeandered line): the activity of a vertex is that of its place in the valley, and its level is the level the
 * stream has at that place, taken as a running minimum down the window, so it never rises and never stands above the
 * valley floor the line has moved onto. Everything about the ground is asked of a {@link PlanformLand}.
 */
final class PlanformStream {
    /** Activity below this does not open a window. */
    static final double ACT_MIN = 0.02;
    /** Both neck points of a cutoff need at least this activity. */
    static final double ACT_CUT = 0.05;

    final PlanformLand land;
    final int iterations;
    /** The line moves over the relief before the erosion: its new vertices are traced to the drawn ones and its cutoffs do
     * not count. */
    final boolean oldSurface;
    final Planform.Parameters p;
    final ChannelNetwork.Parameters np;
    final int k;
    final int seed;
    final double[][] d;
    /** The line before revision 4 shifted it into meanders, vertex for vertex with the drawn line. */
    final double[][] axis;
    final Planform.StreamResult res;
    final int n;
    double[] arc;
    double[] w0;
    double[] act;
    double widest;
    final List<Line> lines = new ArrayList<>();
    Grid fixed;
    private Grid moving;
    private final CourseSearch candidates = new CourseSearch();
    private final MeshBuffer buffer;
    boolean[] inWindow;

    PlanformStream(Planform.Run run, int k, int seed, double[][] axis, double[][] drawn, Planform.StreamResult res) {
        this.axis = axis;
        this.land = new PlanformLand.OnLattice(run, k, drawn);
        this.iterations = run.iterations;
        this.oldSurface = run.oldSurface;
        this.p = run.p;
        this.np = run.np;
        this.k = k;
        this.seed = seed;
        this.d = drawn;
        this.res = res;
        this.n = drawn[0].length;
        this.buffer = new MeshBuffer();
    }

    PlanformStream(CourseLand land, int river, int seed, double[][] drawn, MeshBuffer buffer) {
        this.buffer = buffer;
        this.axis = land.axis;
        this.land = land;
        this.p = land.parameters;
        this.np = land.rules.network;
        this.iterations = p.iterations;
        this.oldSurface = false;
        this.k = river;
        this.seed = seed;
        this.d = drawn;
        this.res = new Planform.StreamResult();
        this.n = axis[0].length;
    }

    boolean prepare() {
        if (n < 8 || iterations <= 0) return false;
        arc = ChannelNetwork.arc(d);
        w0 = new double[n];
        for (int q = 0; q < n; q++) {
            w0[q] = land.width(q);
            widest = Math.max(widest, w0[q]);
        }
        act = activity();
        if (p.survey) {
            res.beforeX = d[0].clone();
            res.beforeZ = d[1].clone();
        }
        windows();
        if (lines.isEmpty()) return false;
        res.evolved = true;
        res.windows = lines.size();
        for (Line l : lines) res.activeBefore += arc[l.b] - arc[l.a];
        double cell = pairHold(widest, widest);
        fixed = new Grid(cell, 256);
        // Every drawn vertex outside the windows (anchors included); inWindow[q]: the drawn segment q, q + 1 no longer exists.
        inWindow = new boolean[n];
        for (int q = 0, li = 0; q < n; q++) {
            while (li < lines.size() && q >= lines.get(li).b) li++;
            boolean inside = li < lines.size() && q >= lines.get(li).a && q < lines.get(li).b;
            inWindow[q] = inside;
            if (inside && q > lines.get(li).a) continue;
            fixed.add(d[0][q], d[1][q], -1, q);
        }
        return true;
    }

    void evolve() {
        double cell = pairHold(widest, widest);
        int total = iterations;
        for (int it = 1; it <= total; it++) {
            for (Line l : lines) if (!(land instanceof GorgeLand gorge && gorge.stopped(l))) step(l);
            if (it % p.searchEvery == 0 || it == total) {
                for (Line l : lines) land.passes(l);
                search(it, cell);
                for (Line l : lines) if (!(land instanceof GorgeLand gorge && gorge.stopped(l))) remesh(l);
            }
        }
        if (p.joinWidths > 0.0) for (Line l : lines) join(l);
    }

    double[][] run() {
        if (!prepare()) return d;
        evolve();
        // A window that cut no loop and ends no longer than it was drawn has only lost bends: it keeps the drawing.
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            if (l.cut) continue;
            double length = 0.0;
            for (int i = 1; i < l.m; i++) length += Math.sqrt((l.x[i] - l.x[i - 1]) * (l.x[i] - l.x[i - 1]) + (l.z[i] - l.z[i - 1]) * (l.z[i] - l.z[i - 1]));
            if (length > (arc[l.b] - arc[l.a]) * (1.0 + 1e-9)) continue;
            Line drawn = mesh(l.a, l.b, l.refWidth);
            drawn.asDrawn = true;
            lines.set(li, drawn);
            res.keptAsDrawn++;
            res.activeBefore -= arc[l.b] - arc[l.a];
        }
        if (res.keptAsDrawn == lines.size()) return d;
        if (crosses(pairHold(widest, widest))) {
            res.reverted = true;
            res.cutoffs.clear();
            return d;
        }
        res.line = assemble();
        land.leave(lines, w0, res);
        return res.line;
    }

    // ----------------------------------------------------------------------------------------------------- activity

    /**
     * Where the line may migrate, 0 .. 1 per drawn vertex: gentle (the meander slope gate of revision 4), wide enough,
     * alluvial (planed floor), in erodible rock and with floor of this stream across the valley (beltMinWidths to
     * beltFullWidths widths); a smooth lower envelope of the product, tapered to zero at both ends of the stream and
     * beside every tributary junction.
     */
    private double[] activity() {
        double[] raw = new double[n];
        double[] quarter = new double[n];
        boolean course = land instanceof CourseLand;
        double[][] nrm = course ? null : ChannelNetwork.normals(d);
        double total = arc[n - 1];
        boolean survey = p.survey;
        if (survey) {
            res.surveyBelt = new double[n];
            res.surveySlope = new double[n];
            res.surveyRock = new double[n];
            res.surveyAlluvial = new double[n];
        }
        double[] fpSum = course ? null : new double[n + 1];
        if (!course) for (int q = 0; q < n; q++) fpSum[q + 1] = fpSum[q] + d[4][q];
        for (int q = 0; q < n; q++) {
            double w = w0[q];
            double lambda = np.meanderWavelengthWidths * w;
            quarter[q] = p.gateSmoothWavelengths * lambda;
            double slope = ChannelNetwork.slopeOver(d[2], arc, q, lambda);
            if (land instanceof CourseLand stations) {
                raw[q] = stations.activity(q, slope);
                if (w >= 24 && slope < 0.01 && !(stations instanceof GorgeLand)) {
                    // A broad floodplain can erode on one side alone. A high bank opposite it still limits each move.
                    double plain = Planform.smooth((stations.left[q] + stations.right[q]) / w - 6);
                    double free = Planform.smooth((Math.max(stations.freeLeft[q], stations.freeRight[q]) / w - 2) / 3);
                    raw[q] *= 1 + 2 * plain * free * Planform.smooth((0.01 - slope) / 0.006);
                }
                continue;
            }
            double gs = np.meanderMaxSlope > 0.0 ? ChannelNetwork.clamp01((np.meanderMaxSlope - slope) / (0.25 * np.meanderMaxSlope)) : 0.0;
            double gw = ChannelNetwork.clamp01((w - 0.75 * p.minWidth) / (0.5 * p.minWidth));
            double gr = land.softness(q);
            int lo = Math.max(0, q - 6);
            int hi = Math.min(n - 1, q + 6);
            double fp = (fpSum[hi + 1] - fpSum[lo]) / (hi - lo + 1);
            double ga = land.looseness(fp);
            double g = gs * gw * gr * ga;
            if (!land.mayMove(q) || land.pinned(q)) g = 0.0;
            double belt = Double.NaN;
            if (g > 0.0 || survey) {
                double left = land.floor(q, nrm[0][q], nrm[1][q]);
                double right = land.floor(q, -nrm[0][q], -nrm[1][q]);
                belt = (left + right) / w;
                g *= ChannelNetwork.clamp01((belt - p.beltMinWidths) / (p.beltFullWidths - p.beltMinWidths));
            }
            raw[q] = g;
            if (survey) {
                res.surveyBelt[q] = belt;
                res.surveySlope[q] = gs;
                res.surveyRock[q] = gr;
                res.surveyAlluvial[q] = ga;
            }
        }
        boolean alluvial = course && !(land instanceof GorgeLand);
        double[] a = alluvial ? CourseFilters.average(raw, arc, w0) : ChannelNetwork.envelope(raw, arc, quarter);
        for (int q = 0; q < n; q++) {
            if (alluvial && (land.softness(q) == 0 || w0[q] < p.minWidth)) a[q] = 0;
            a[q] *= Planform.smooth(Math.min(arc[q], total - arc[q]) / (p.taperWidths * w0[q]));
        }
        for (double f : land.junctions()) {
            // The vertices a tributary may join (param f .. f + 2, one node of margin either way) do not move.
            int qa = -1;
            int qb = -1;
            for (int q = 0; q < n; q++) {
                if (d[5][q] >= f - 1.0 && d[5][q] <= f + 3.0) {
                    if (qa < 0) qa = q;
                    qb = q;
                }
            }
            if (qa < 0) continue;
            for (int q = qa; q <= qb; q++) a[q] = 0.0;
            for (int q = qa - 1; q >= 0; q--) {
                double s = (arc[qa] - arc[q]) / (p.taperWidths * w0[q]);
                if (s >= 1.0) break;
                a[q] *= Planform.smooth(s);
            }
            for (int q = qb + 1; q < n; q++) {
                double s = (arc[q] - arc[qb]) / (p.taperWidths * w0[q]);
                if (s >= 1.0) break;
                a[q] *= Planform.smooth(s);
            }
        }
        for (int q = 0; q < a.length; q++) if (land.pinned(q)) a[q] = 0.0;
        a[0] = 0.0;
        a[n - 1] = 0.0;
        if (survey) res.surveyActivity = a.clone();
        return a;
    }

    private void windows() {
        int q = 0;
        while (q < n) {
            if (!(act[q] > ACT_MIN)) {
                q++;
                continue;
            }
            int first = q;
            while (q < n && act[q] > ACT_MIN) q++;
            int a = Math.max(0, first - 1);
            int b = Math.min(n - 1, q);
            if (b < n - 1 && arc[n - 1] - arc[b] < END_STUB_WIDTHS * w0[n - 1] && !pinned(b, n - 1)) {
                b = n - 1;
                q = n;
            }
            double wRef = w0[(a + b) >>> 1];
            if (arc[b] - arc[a] < p.minWindowWavelengths * np.meanderWavelengthWidths * wRef) continue;
            if (land instanceof CourseLand stations && !(land instanceof GorgeLand)) {
                double mobile = 0;
                for (int i = a + 1; i < b; i++) {
                    if (stations.mayMove(i)) mobile += act[i] * (arc[i] - arc[i - 1]);
                }
                if (mobile < 0.5 * np.meanderWavelengthWidths * wRef) continue;
            }
            lines.add(mesh(a, b, wRef));
        }
    }

    /** A window ending closer than this many widths to the end of its stream runs to the end vertex. */
    static final double END_STUB_WIDTHS = 2.0;

    /** True when a vertex a tributary may join lies in a .. b. */
    private boolean pinned(int a, int b) {
        for (int q = a; q <= b; q++) if (land.pinned(q)) return true;
        for (double f : land.junctions()) {
            for (int q = a; q <= b; q++) if (d[5][q] >= f - 1.0 && d[5][q] <= f + 3.0) return true;
        }
        return false;
    }

    double meshAt(double t) {
        double w = Planform.lerp(w0, t);
        if (land instanceof CourseLand && !(land instanceof GorgeLand) && w < 8) return Math.min(w, 6.4);
        return Math.max(p.minMesh, p.meshWidths * w);
    }

    /** Point of the drawn line at arc s (x, z, fractional vertex index); beyond either end the line continues as its
     * point reflection through the end vertex. */
    private void pointAt(double s, double[] out) {
        double total = arc[n - 1];
        if (s < 0.0) {
            interpolate(Math.min(total, -s), out);
            out[0] = 2.0 * d[0][0] - out[0];
            out[1] = 2.0 * d[1][0] - out[1];
            out[2] = 0.0;
        } else if (s > total) {
            interpolate(Math.max(0.0, 2.0 * total - s), out);
            out[0] = 2.0 * d[0][n - 1] - out[0];
            out[1] = 2.0 * d[1][n - 1] - out[1];
            out[2] = n - 1;
        } else {
            interpolate(s, out);
        }
    }

    private void interpolate(double s, double[] out) {
        int i = ChannelNetwork.atOrBefore(arc, s);
        if (i >= n - 1) i = n - 2;
        double len = arc[i + 1] - arc[i];
        double f = len > 0.0 ? Math.max(0.0, Math.min(1.0, (s - arc[i]) / len)) : 0.0;
        out[0] = d[0][i] + f * (d[0][i + 1] - d[0][i]);
        out[1] = d[1][i] + f * (d[1][i + 1] - d[1][i]);
        out[2] = i + f;
    }

    Line mesh(int a, int b, double wRef) {
        Line l = new Line();
        l.a = a;
        l.b = b;
        l.refWidth = wRef;
        l.ensure(64);
        double[] pt = new double[3];
        l.x[0] = d[0][a];
        l.z[0] = d[1][a];
        l.t[0] = a;
        l.v[0] = a;
        l.m = 1;
        double pos = arc[a];
        while (true) {
            double ds = meshAt(l.t[l.m - 1]);
            double next = pos + ds;
            if (next > arc[b] - 0.5 * ds) break;
            pointAt(next, pt);
            l.ensure(l.m + 2);
            l.x[l.m] = pt[0];
            l.z[l.m] = pt[1];
            l.t[l.m] = pt[2];
            l.v[l.m] = (int) (pt[2] + 0.5);
            l.m++;
            pos = next;
        }
        l.x[l.m] = d[0][b];
        l.z[l.m] = d[1][b];
        l.t[l.m] = b;
        l.v[l.m] = b;
        l.m++;
        double dsA = meshAt(a);
        pointAt(arc[a] - dsA, pt);
        l.px = pt[0];
        l.pz = pt[1];
        double dsB = meshAt(b);
        pointAt(arc[b] + dsB, pt);
        l.qx = pt[0];
        l.qz = pt[1];
        // The memory of the bends above the window, which do not move: one sweep over five decay lengths of the drawn line.
        double lagLen = p.lagWidths * w0[a];
        double memory = 0.0;
        double[] u = new double[3];
        double[] v = new double[3];
        for (double s = arc[a] - 5.0 * lagLen; s < arc[a] - 0.5 * dsA; s += dsA) {
            pointAt(s - dsA, u);
            pointAt(s, pt);
            pointAt(s + dsA, v);
            double c = menger(u[0], u[1], pt[0], pt[1], v[0], v[1]) * w0[a];
            double step = dsA / lagLen;
            memory = (memory + step * bend(c)) / (1.0 + step);
        }
        l.lag0 = memory;
        refresh(l);
        return l;
    }

    /**
     * Per-vertex width, level and erodibility (activity x ground heterogeneity) after the vertices changed. The valley
     * position of a vertex is followed from where it was: along the unmeandered line while the next vertex of that line
     * is nearer, inside the window. The level is the running minimum, from the upstream anchor down, of the stream level
     * at those valley positions.
     */
    private void refresh(Line l) {
        double scale = p.heteroWidths * l.refWidth;
        int noiseSeed = np.seed * 7919 + 17;
        double level = d[2][l.a];
        for (int i = 0; i < l.m; i++) {
            l.wv[i] = Planform.lerp(w0, l.t[i]);
            int v = Math.max(l.a, Math.min(l.b, l.v[i]));
            if (i == 0) {
                v = l.a;
            } else if (i == l.m - 1) {
                v = l.b;
            } else {
                v = nearest(axis, l, v, l.x[i], l.z[i]);
            }
            l.v[i] = v;
            if (d[2][v] < level) level = d[2][v];
            l.lv[i] = level;
            double e = act[v];
            if (e > 0.0 && p.heterogeneity != 0.0) {
                e *= Math.max(0.0, 1.0 + p.heterogeneity * (2.0 * ValueNoise.at(noiseSeed, l.x[i] / scale, l.z[i] / scale) - 1.0));
            }
            l.ev[i] = l.plugs == null ? e : e * l.plugs.softness(l.x[i], l.z[i]);
            l.fv[i] = 0.5 * l.wv[i] + p.funnelSlope * Math.min(arc[v] - arc[l.a], arc[l.b] - arc[v]);
        }
        double along = 0.0;
        for (int i = 1; i < l.m; i++) {
            along += Math.sqrt((l.x[i] - l.x[i - 1]) * (l.x[i] - l.x[i - 1]) + (l.z[i] - l.z[i - 1]) * (l.z[i] - l.z[i - 1]));
            l.mv[i] = along;
        }
        for (int i = 0; i < l.m; i++) l.mv[i] = Planform.smooth(Math.min(l.mv[i], along - l.mv[i]) / (2.0 * l.wv[i]));
    }

    /**
     * A window meets its anchors along the fixed line: the stretch within joinWidths widths of line from an anchor is
     * replaced by the cubic that leaves the anchor in the direction of the fixed line there and reaches the evolved line,
     * joinWidths away, in that line's own direction (tangents as long as the chord: one turn, no S). Not at the end of the stream. Bends travel down
     * the valley and the straightening pulls the last of them onto the chord to the downstream anchor; without this the
     * line met the fixed line there at an angle. The vertices keep their number and their place along the stretch.
     */
    private void join(Line l) {
        if (l.m < 8) return;
        double[] along = l.arcL;
        along[0] = 0.0;
        for (int i = 1; i < l.m; i++) {
            along[i] = along[i - 1] + Math.sqrt((l.x[i] - l.x[i - 1]) * (l.x[i] - l.x[i - 1]) + (l.z[i] - l.z[i - 1]) * (l.z[i] - l.z[i - 1]));
        }
        double total = along[l.m - 1];
        // The two stretches do not meet: each at most a third of the window.
        int up = 0;
        while (up + 2 < l.m && along[up] < Math.min(p.joinWidths * l.wv[0], total / 3.0)) up++;
        int down = l.m - 1;
        while (down - 2 > 0 && total - along[down] < Math.min(p.joinWidths * l.wv[l.m - 1], total / 3.0)) down--;
        if (up >= 2 && up + 1 < l.m) hermite(l, 0, up, l.x[0] - l.px, l.z[0] - l.pz, l.x[up + 1] - l.x[up - 1], l.z[up + 1] - l.z[up - 1], along);
        // The end of the stream is a point, not a line to follow: the mouth extension continues the line as it arrives.
        if (down <= l.m - 3 && down >= 1 && l.b < n - 1) {
            hermite(l, down, l.m - 1, l.x[down + 1] - l.x[down - 1], l.z[down + 1] - l.z[down - 1], l.qx - l.x[l.m - 1], l.qz - l.z[l.m - 1], along);
        }
        refresh(l);
    }

    static int nearest(double[][] axis, Line l, int v, double x, double z) {
        double best = axisDistance(axis, v, x, z);
        for (int moves = 0; moves < 4096; moves++) {
            double up = v > l.a ? axisDistance(axis, v - 1, x, z) : Double.MAX_VALUE;
            double down = v < l.b ? axisDistance(axis, v + 1, x, z) : Double.MAX_VALUE;
            if (down < best && down <= up) {
                v++;
                best = down;
            } else if (up < best) {
                v--;
                best = up;
            } else {
                break;
            }
        }
        return v;
    }

    private static double axisDistance(double[][] axis, int v, double x, double z) {
        double dx = axis[0][v] - x;
        double dz = axis[1][v] - z;
        return dx * dx + dz * dz;
    }

    // ----------------------------------------------------------------------------------------------------- migration

    /**
     * The driving curvature c / (1 + (c / sharpBend)^2): the dimensionless curvature itself in gentle bends, largest at
     * sharpBend and falling beyond it, so a bend that tightens loses its drive while the local term keeps opening it.
     */
    double bend(double c) {
        double r = c / p.sharpBend;
        return c / (1.0 + r * r);
    }

    /**
     * One iteration: every interior vertex moves along its normal by rate x width x (local x c + lagged x memory) x
     * erodibility x room, where c is curvature x width (positive turning left), the memory is the upstream average of
     * the driving curvature with decay length lagWidths widths (one implicit sweep down the line), and the room is that
     * of the bank the move is toward. Positive is toward the outside of a left turn. Old positions only (Jacobi).
     */
    private void step(Line l) {
        int m = l.m;
        double[] x = l.x;
        double[] z = l.z;
        PlanformGeometry.curvatures(l);
        double memory = l.lag0;
        l.nx[m - 1] = x[m - 1];
        l.nz[m - 1] = z[m - 1];
        for (int i = 0; i < m - 1; i++) {
            double c = i > 0 ? 0.25 * l.cw[i - 1] + 0.5 * l.cw[i] + 0.25 * l.cw[i + 1] : l.cw[i];
            double w = l.wv[i], a = l.arcL[i] / (p.lagWidths * w);
            double drive = bend(c);
            memory = (memory + a * drive) / (1.0 + a);
            l.nx[i] = x[i];
            l.nz[i] = z[i];
            double e = l.ev[i];
            if (i == 0 || l.hold[i]) continue;
            double tx = x[i + 1] - x[i - 1];
            double tz = z[i + 1] - z[i - 1];
            double tl = l.chord[i];
            if (tl == 0.0) continue;
            // Two straightening terms beside the bend model: the part of the curvature that only this vertex has (a zigzag
            // of the mesh), and what a bend is tighter than tightBend. Together they never carry a vertex more than half
            // way to the chord of its neighbours, so they cannot overshoot whatever the spacing.
            double over = c > p.tightBend ? c - p.tightBend : c < -p.tightBend ? c + p.tightBend : 0.0;
            // The straightening does not wait for the bank to be erodible: where the activity fades (toward an anchor, a
            // junction, harder rock) a bend the moving part leaves behind must still be able to open.
            double straighten = -p.rate * w * Math.max(1.0, e) * l.mv[i] * (p.zigzag * (l.cw[i] - c) + p.tightPenalty * over);
            double sag = 0.5 * Math.abs((x[i] - x[i - 1]) * tz - (z[i] - z[i - 1]) * tx) / tl;
            if (straighten > sag) straighten = sag;
            else if (straighten < -sag) straighten = -sag;
            double move = straighten + p.rate * w * e * (p.local * drive + p.lagged * memory);
            if (move == 0.0) continue;
            double cap = p.maxStepWidths * w;
            if (move > cap) move = cap;
            else if (move < -cap) move = -cap;
            // Left normal (-tz, tx) / tl; a positive move goes to the right of a left turn, the outer bank.
            double sign = move > 0.0 ? -1.0 : 1.0;
            double ux = sign * -tz / tl;
            double uz = sign * tx / tl;
            double room = land.room(l, i, ux, uz);
            if (room == 0.0) continue;
            // The funnel: near an anchor a vertex may not leave the unmeandered line by more than half a width plus
            // funnelSlope times its distance from the anchor along the valley; moves back toward that line are free.
            double ox = x[i] - axis[0][l.v[i]];
            double oz = z[i] - axis[1][l.v[i]];
            if (ux * ox + uz * oz > 0.0) {
                room *= Planform.smooth((l.fv[i] - Math.sqrt(ox * ox + oz * oz)) / w);
                if (room == 0.0) continue;
            }
            double dist = Math.abs(move) * room;
            l.nx[i] = x[i] + ux * dist;
            l.nz[i] = z[i] + uz * dist;
        }
        double[] sx = l.x;
        double[] sz = l.z;
        l.x = l.nx;
        l.z = l.nz;
        l.nx = sx;
        l.nz = sz;
    }

    // ----------------------------------------------------------------------------------------------------- necks

    double pairNeck(double wa, double wb) {
        double w = 0.5 * (wa + wb);
        return Math.max(p.neckWidths * w, w + p.neckGap);
    }

    double pairHold(double wa, double wb) {
        return pairNeck(wa, wb) + p.holdWidths * 0.5 * (wa + wb);
    }

    /**
     * Neck search, in window order then vertex order. For vertex i the partner is the vertex furthest down the same
     * window that is closer than the neck distance with enough line between; if every gate passes the loop between them
     * is cut (the line takes the shortcut, the loop is recorded whole) and the search goes on from the partner. A vertex
     * closer than the hold distance to a part of the stream it cannot cut to (a failed gate, another window, the fixed
     * line) is held until the next search, so the line cannot cross itself.
     */
    private void search(int iteration, double cell) {
        Grid grid = indexMesh(cell);
        candidates.begin();
        int heldCount = 0;
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            int base = l.searchBase;
            boolean any = false;
            // The chord column is free until the next step. A failed gate already seen upstream
            // holds this vertex only if it does not start a cutoff of its own.
            for (int i = 1; i < l.m - 1; i++) {
                double wi = l.wv[i];
                candidates.collect(grid, fixed, grid.cx[base + i], grid.cz[base + i], li, base, i);
                double reach = pairHold(wi, widest);
                double limit = reach * reach;
                int best = partner(l, i, wi, limit);
                boolean held = candidates.held;
                if (!held && best < 0) held = blocked(grid, li, l, i, wi, limit);
                if (best >= 0) {
                    if (land instanceof GorgeLand gorge) {
                        gorge.stop(l);
                        break;
                    }
                    if (candidates.canCut) {
                        cut(l, i, best, candidates.bestDistance, iteration);
                        for (int j = i + 1; j < best; j++) if (l.hold[j]) heldCount--;
                        any = true;
                        i = best - 1;
                        continue;
                    }
                    held = true;
                    if (!l.hold[best]) heldCount++;
                    l.hold[best] = true;
                }
                if (held && !l.hold[i]) {
                    l.hold[i] = true;
                    heldCount++;
                }
            }
            if (any) compact(l);
        }
        res.held = Math.max(res.held, heldCount);
    }

    private Grid indexMesh(double cell) {
        int count = 0;
        for (Line l : lines) count += l.m;
        if (moving == null) moving = new Grid(cell, count);
        else {
            moving.count = 0;
            java.util.Arrays.fill(moving.head, -1);
        }
        Grid grid = moving;
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            l.searchBase = grid.count;
            l.arcL[0] = 0.0;
            for (int i = 0; i < l.m; i++) {
                l.hold[i] = false;
                l.gone[i] = false;
                l.chord[i] = 0;
                if (i > 0) {
                    double dx = l.x[i] - l.x[i - 1];
                    double dz = l.z[i] - l.z[i - 1];
                    l.arcL[i] = l.arcL[i - 1] + Math.sqrt(dx * dx + dz * dz);
                }
                grid.add(l.x[i], l.z[i], li, i);
            }
        }
        return grid;
    }

    /** Furthest downstream neck and the holds due to failed gates at this vertex. */
    private int partner(Line l, int i, double wi, double limit) {
        int best = -1;
        candidates.held = l.chord[i] != 0;
        double x = l.x[i], z = l.z[i], here = l.arcL[i];
        for (int at = 0; at < candidates.movingCount; at++) {
            int j = candidates.moving(at) - l.searchBase;
            if (j <= i && j != 0) continue;
            double wj = l.wv[j], between = Math.abs(l.arcL[j] - here);
            if (between < p.neckArcWidths * 0.5 * (wi + wj)) continue;
            double ex = l.x[j] - x, ez = l.z[j] - z;
            double squared = ex * ex + ez * ez;
            if (squared >= limit) continue;
            double hold = pairHold(wi, wj);
            // Only reject strictly beyond the squared bound. At the boundary the
            // original comparison with the rounded square root still decides.
            if (squared > hold * hold) continue;
            double dist = Math.sqrt(squared);
            if (dist >= hold || between < p.neckArcRatio * dist) continue;
            boolean neck = j > i && dist < pairNeck(wi, wj);
            boolean passes = cuttable(l, Math.min(i, j), Math.max(i, j));
            if (neck && j > best) {
                best = j;
                candidates.bestDistance = dist;
                candidates.canCut = passes;
            }
            if (!passes) {
                if (j > i) l.chord[j] = 1;
                if (!neck) candidates.held = true;
            }
        }
        return best;
    }

    /** Another window or a fixed reach can hold this vertex but never cut it. Stop at the first hold. */
    private boolean blocked(Grid grid, int li, Line l, int i, double wi, double limit) {
        for (int at = candidates.otherStart; at < candidates.otherEnd(); at++) {
            int e = candidates.moving(at);
            double ex = grid.x[e] - l.x[i], ez = grid.z[e] - l.z[i];
            double squared = ex * ex + ez * ez;
            if (squared >= limit) continue;
            int lj = grid.line[e];
            Line o = lines.get(lj);
            int j = e - o.searchBase;
            double wj = o.wv[j];
            double between = lj > li ? l.arcL[l.m - 1] - l.arcL[i] + arc[o.a] - arc[l.b] + o.arcL[j]
                : l.arcL[i] + arc[l.a] - arc[o.b] + o.arcL[o.m - 1] - o.arcL[j];
            if (between < p.neckArcWidths * 0.5 * (wi + wj)) continue;
            double dist = Math.sqrt(squared);
            if (dist < pairHold(wi, wj) && between >= p.neckArcRatio * dist) return true;
        }
        for (int at = 0; at < candidates.fixedCount; at++) {
            int q = candidates.fixed(at);
            double ex = d[0][q] - l.x[i], ez = d[1][q] - l.z[i];
            double squared = ex * ex + ez * ez;
            if (squared >= limit) continue;
            double dist = Math.sqrt(squared);
            if (dist >= pairHold(wi, w0[q])) continue;
            double between = q <= l.a ? l.arcL[i] + arc[l.a] - arc[q] : l.arcL[l.m - 1] - l.arcL[i] + arc[q] - arc[l.b];
            if (between >= p.neckArcRatio * dist && between >= p.neckArcWidths * 0.5 * (wi + w0[q])) return true;
        }
        return false;
    }

    /** The gates of a cutoff from vertex i to vertex j of one window, the distance and arc tests apart. */
    private boolean cuttable(Line l, int i, int j) {
        if (act[l.v[i]] < ACT_CUT || act[l.v[j]] < ACT_CUT) return false;
        double drop = l.lv[i] - l.lv[j];
        if (drop > p.cutoffMaxDrop) return false;
        return land.neck(l, i, j);
    }

    private void cut(Line l, int i, int j, double dist, int iteration) {
        Planform.Cutoff c = new Planform.Cutoff();
        c.stream = k;
        c.index = res.cutoffs.size();
        c.iteration = iteration;
        c.x0 = l.x[i];
        c.z0 = l.z[i];
        c.x1 = l.x[j];
        c.z1 = l.z[j];
        c.neck = dist;
        c.bypassed = l.arcL[j] - l.arcL[i];
        c.drop = l.lv[i] - l.lv[j];
        c.level = l.lv[j];
        c.width = 0.5 * (l.wv[i] + l.wv[j]);
        c.loopX = java.util.Arrays.copyOfRange(l.x, i, j + 1);
        c.loopZ = java.util.Arrays.copyOfRange(l.z, i, j + 1);
        c.loopT = java.util.Arrays.copyOfRange(l.t, i, j + 1);
        res.cutoffs.add(c);
        if (land instanceof CourseLand stations) stations.log.trial(c, stations);
        if (land instanceof CourseLand) {
            if (l.plugs == null) l.plugs = new CoursePlugs();
            l.plugs.leave(c);
        }
        for (int q = i + 1; q < j; q++) l.gone[q] = true;
        l.cut = true;
    }

    /** Removes the bypassed vertices and rounds the two corners each cutoff leaves (two passes over the vertices beside it). */
    private void compact(Line l) {
        int m = 0;
        boolean[] corner = new boolean[l.m];
        for (int i = 0; i < l.m; i++) {
            if (l.gone[i]) {
                if (m > 0) corner[m - 1] = true;
                continue;
            }
            l.x[m] = l.x[i];
            l.z[m] = l.z[i];
            l.t[m] = l.t[i];
            l.v[m] = l.v[i];
            l.lv[m] = l.lv[i];
            l.hold[m] = l.hold[i];
            m++;
        }
        l.m = m;
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 1; i < m - 1; i++) {
                l.nx[i] = l.x[i];
                l.nz[i] = l.z[i];
                boolean near = false;
                for (int q = Math.max(0, i - 2); q <= Math.min(m - 2, i + 1); q++) near |= corner[q];
                if (!near || !(act[l.v[i]] > 0.0)) continue;
                l.nx[i] = 0.5 * l.x[i] + 0.25 * (l.x[i - 1] + l.x[i + 1]);
                l.nz[i] = 0.5 * l.z[i] + 0.25 * (l.z[i - 1] + l.z[i + 1]);
            }
            for (int i = 1; i < m - 1; i++) {
                l.x[i] = l.nx[i];
                l.z[i] = l.nz[i];
            }
        }
    }

    // ----------------------------------------------------------------------------------------------------- mesh

    /** Keeps the spacing near the mesh width: vertices closer than 0.6 of it to the one before are dropped, gaps over 1.4 filled. */
    void remesh(Line l) {
        int m = l.m;
        buffer.capture(l);
        double[] ox = buffer.x, oz = buffer.z, ot = buffer.t;
        int out = 1;
        int last = 0;
        for (int j = 1; j < m; j++) {
            double dx = ox[j] - ox[last];
            double dz = oz[j] - oz[last];
            double len = Math.sqrt(dx * dx + dz * dz);
            double target = meshAt(0.5 * (ot[last] + ot[j]));
            if (j < m - 1 && len < 0.6 * target) continue;
            if (len > 1.4 * target && j == last + 1) out = fillGap(l, last, out, (int) Math.ceil(len / target));
            l.ensure(out + 2);
            // Only the prefix below out has been written, even when the line grew.
            if (out != j) {
                l.x[out] = ox[j];
                l.z[out] = oz[j];
                l.t[out] = ot[j];
                l.v[out] = buffer.v[j];
                l.hold[out] = buffer.hold[j];
            }
            out++;
            last = j;
        }
        l.m = out;
        refresh(l);
    }

    private int fillGap(Line l, int last, int out, int parts) {
        int j = last + 1;
        for (int s = 1; s < parts; s++) {
            double u = (double) s / parts;
            spline(buffer.x, buffer.z, l.m, last, u, l.px, l.pz, l.qx, l.qz, buffer.point);
            l.ensure(out + 2);
            l.x[out] = buffer.point[0];
            l.z[out] = buffer.point[1];
            l.t[out] = buffer.t[last] + u * (buffer.t[j] - buffer.t[last]);
            l.v[out] = buffer.v[last];
            l.hold[out] = buffer.hold[last] || buffer.hold[j];
            out++;
        }
        return out;
    }

    /** True when a coarse evolved segment crosses a non-neighbour on the evolved or drawn line. */
    private boolean crosses(double cell) {
        int count = 0;
        for (int q = 0; q + 1 < n; q++) if (!inWindow[q]) count++;
        for (Line l : lines) count += l.asDrawn ? l.b - l.a : l.m - 1;
        Grid grid = new Grid(cell, count);
        for (int q = 0; q + 1 < n; q++) {
            if (!inWindow[q]) grid.addSegment(d[0][q], d[1][q], d[0][q + 1], d[1][q + 1], -1, q);
        }
        // Retained windows emit the original vertices, so their edges belong to the fixed line here.
        for (Line l : lines) {
            if (!l.asDrawn) continue;
            for (int q = l.a; q < l.b; q++) {
                grid.addSegment(d[0][q], d[1][q], d[0][q + 1], d[1][q + 1], -1, q);
            }
        }
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            if (l.asDrawn) continue;
            for (int i = 0; i + 1 < l.m; i++) {
                if (crossesIndexed(grid, l, i)) return true;
                grid.addSegment(l.x[i], l.z[i], l.x[i + 1], l.z[i + 1], li, i);
            }
        }
        return false;
    }

    private boolean crossesIndexed(Grid grid, Line l, int i) {
        double ax = l.x[i], az = l.z[i], bx = l.x[i + 1], bz = l.z[i + 1];
        // The crossing point belongs to a cell in both segments' bounding rectangles.
        int minX = grid.cellOf(Math.min(ax, bx)), maxX = grid.cellOf(Math.max(ax, bx));
        int minZ = grid.cellOf(Math.min(az, bz)), maxZ = grid.cellOf(Math.max(az, bz));
        for (int cz = minZ; cz <= maxZ; cz++) {
            for (int cx = minX; cx <= maxX; cx++) {
                for (int e = grid.first(cx, cz); e >= 0; e = grid.next[e]) {
                    if (grid.cx[e] != cx || grid.cz[e] != cz) continue;
                    int j = grid.index[e];
                    Line other = grid.line[e] < 0 ? null : lines.get(grid.line[e]);
                    if (other == l && j + 1 == i) continue;
                    if (other == null && ((i == 0 && j == l.a - 1) || (i == l.m - 2 && j == l.b))) continue;
                    double ex = other == null ? d[0][j + 1] : other.x[j + 1];
                    double ez = other == null ? d[1][j + 1] : other.z[j + 1];
                    if (!segmentsCross(ax, az, bx, bz, grid.x[e], grid.z[e], ex, ez)) continue;
                    String pair = other == null ? "window against the fixed line"
                        : other == l ? "window, " + (i - j) + " vertices apart" : "two windows";
                    res.crossing = pair + " at " + Math.round(ax) + "," + Math.round(az);
                    return true;
                }
            }
        }
        return false;
    }

    // ----------------------------------------------------------------------------------------------------- output

    /**
     * The stream as handed on: drawn vertices outside the windows exactly as they came, each window as its coarse line
     * rounded by a cubic B-spline of its vertices at outSpacing blocks. Area, floodplain share and node position follow t; the level
     * is that of the coarse vertices (see refresh), linear between them, so it never rises.
     */
    private double[][] assemble() {
        Rows r = new Rows();
        ArrayList<Double> originalVertex = oldSurface ? new ArrayList<>() : null;
        int cursor = 0;
        double[] pt = new double[2];
        double[] axisArc = ChannelNetwork.arc(axis);
        for (Line l : lines) {
            for (int q = cursor; q <= l.a; q++) {
                    if (originalVertex != null) originalVertex.add((double) q);
                    r.add(d[0][q], d[1][q], d[2][q], d[3][q], d[4][q], d[5][q]);
                }
            int first = r.m;
            if (l.asDrawn) {
                for (int q = l.a + 1; q < l.b; q++) {
                    if (originalVertex != null) originalVertex.add((double) q);
                    r.add(d[0][q], d[1][q], d[2][q], d[3][q], d[4][q], d[5][q]);
                }
                cursor = l.b;
                continue;
            }
            for (int i = 0; i + 1 < l.m; i++) {
                double dx = l.x[i + 1] - l.x[i];
                double dz = l.z[i + 1] - l.z[i];
                int parts = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / p.outSpacing));
                for (int s = 1; s <= parts; s++) {
                    if (i == l.m - 2 && s == parts) break;
                    double u = (double) s / parts;
                    // The end vertices reflected: the curve passes through the anchors, in the direction of its first and
                    // last coarse segment.
                    rounded(l.x, l.z, l.m, i, u, 2.0 * l.x[0] - l.x[1], 2.0 * l.z[0] - l.z[1], 2.0 * l.x[l.m - 1] - l.x[l.m - 2],
                        2.0 * l.z[l.m - 1] - l.z[l.m - 2], pt);
                    double t = l.t[i] + u * (l.t[i + 1] - l.t[i]);
                    double level = l.lv[i] + u * (l.lv[i + 1] - l.lv[i]);
                    if (originalVertex != null) originalVertex.add(t);
                    r.add(pt[0], pt[1], level, Planform.lerp(d[3], t), Planform.lerp(d[4], t), Planform.lerp(d[5], t));
                }
            }
            double after = 0.0;
            for (int q = first - 1; q < r.m; q++) {
                double bx = q + 1 < r.m ? r.v[0][q + 1] : d[0][l.b];
                double bz = q + 1 < r.m ? r.v[1][q + 1] : d[1][l.b];
                after += Math.sqrt((bx - r.v[0][q]) * (bx - r.v[0][q]) + (bz - r.v[1][q]) * (bz - r.v[1][q]));
            }
            res.activeAfter += after;
            int cuts = 0;
            for (Planform.Cutoff c : res.cutoffs) if (c.loopT[0] >= l.a && c.loopT[0] <= l.b) cuts++;
            res.windowInfo.add(new double[] { l.a, l.b, first, r.m - 1, l.refWidth, axisArc[l.b] - axisArc[l.a], arc[l.b] - arc[l.a],
                after, oldSurface ? 0 : cuts });
            moved(l);
            cursor = l.b;
        }
        for (int q = cursor; q < n; q++) {
                    if (originalVertex != null) originalVertex.add((double) q);
                    r.add(d[0][q], d[1][q], d[2][q], d[3][q], d[4][q], d[5][q]);
                }
        double[][] out = new double[6][];
        for (int a = 0; a < 6; a++) out[a] = java.util.Arrays.copyOf(r.v[a], r.m);
        if (originalVertex != null) {
            res.oldVertex = new double[originalVertex.size()];
            for (int q = 0; q < res.oldVertex.length; q++) res.oldVertex[q] = originalVertex.get(q);
        }
        return out;
    }

    private void moved(Line l) {
        for (int i = 1; i < l.m - 1; i++) {
            double ox = Planform.lerp(d[0], l.t[i]);
            double oz = Planform.lerp(d[1], l.t[i]);
            double dist = Math.sqrt((l.x[i] - ox) * (l.x[i] - ox) + (l.z[i] - oz) * (l.z[i] - oz));
            if (dist <= 0.25 * l.wv[i]) continue;
            double span = 0.5 * (Planform.lerp(arc, l.t[i + 1]) - Planform.lerp(arc, l.t[i - 1]));
            // A jump of t across a cutoff is the bypassed loop, counted with the cutoffs.
            span = Math.min(span, 2.0 * meshAt(l.t[i]));
            res.movedLength += span;
            res.movedSum += span * dist;
            res.movedMax = Math.max(res.movedMax, dist);
        }
    }
}
