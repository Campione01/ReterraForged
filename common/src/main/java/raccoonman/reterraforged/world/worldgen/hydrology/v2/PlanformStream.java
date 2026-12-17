package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

/**
 * The planform evolution of one stream (see {@link Planform}). The drawn line is cut into active windows between fixed
 * anchors; outside the windows every vertex is handed on as it came. Inside a window the line is a coarse polyline (about
 * one width between vertices) whose vertices carry their position along the drawn line (t, a fractional vertex index), so
 * that area and node position follow a vertex wherever it moves, and their position along the valley (v, the nearest vertex
 * of the unmeandered line): the activity of a vertex is that of its place in the valley, and its level is the level the
 * stream has at that place, taken as a running minimum down the window, so it never rises and never stands above the
 * valley floor the line has moved onto.
 */
final class PlanformStream {
    /** Activity below this does not open a window. */
    static final double ACT_MIN = 0.02;
    /** Both neck points of a cutoff need at least this activity. */
    static final double ACT_CUT = 0.05;

    final Planform.Run run;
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
    boolean[] inWindow;

    /** One active window: the coarse evolving polyline between two fixed anchors (drawn vertices a and b). */
    static final class Line {
        int a, b;
        int m;
        double[] x, z, t;
        /** Per vertex: the nearest vertex of the unmeandered line (followed as the vertex moves). */
        int[] v;
        /** Per vertex, refreshed after every re-mesh: width, activity x heterogeneity, level, the largest distance from
         * the unmeandered line (the funnel), and how freely the vertex may be straightened (0 at the anchors). */
        double[] wv, ev, lv, fv, mv;
        boolean[] hold;
        /** Points of the drawn line one mesh step beyond either anchor: the neighbours of the end vertices. */
        double px, pz, qx, qz;
        /** Upstream memory arriving at vertex 0, from the fixed line above the window. */
        double lag0;
        double refWidth;
        boolean cut;
        /** The window ended shorter than drawn without a cutoff: it is handed on as revision 4 drew it. */
        boolean asDrawn;
        double[] cw, cs, lag, nx, nz, arcL;
        boolean[] gone;
        /** Hand-over to 5d: the lattice nodes the window's band has lain on so far. */
        final NodeSet swept = new NodeSet();

        void ensure(int size) {
            if (x != null && x.length >= size) return;
            int cap = Math.max(size, x == null ? 64 : x.length * 2);
            x = grow(x, cap);
            z = grow(z, cap);
            t = grow(t, cap);
            v = v == null ? new int[cap] : java.util.Arrays.copyOf(v, cap);
            wv = new double[cap];
            ev = new double[cap];
            lv = new double[cap];
            fv = new double[cap];
            mv = new double[cap];
            cw = new double[cap];
            cs = new double[cap];
            lag = new double[cap];
            nx = new double[cap];
            nz = new double[cap];
            arcL = new double[cap];
            hold = hold == null ? new boolean[cap] : java.util.Arrays.copyOf(hold, cap);
            gone = new boolean[cap];
        }

        static double[] grow(double[] a, int cap) {
            double[] b = new double[cap];
            if (a != null) System.arraycopy(a, 0, b, 0, a.length);
            return b;
        }
    }

    /** A set of lattice nodes (open addressing; node + 1 is stored, 0 is an empty slot). */
    static final class NodeSet {
        int[] keys = new int[256];
        int size;

        void add(int node) {
            if (2 * (size + 1) > keys.length) {
                int[] old = keys;
                keys = new int[old.length * 2];
                size = 0;
                for (int v : old) if (v != 0) put(v);
            }
            put(node + 1);
        }

        private void put(int v) {
            int mask = keys.length - 1;
            int slot = (v * 0x9E3779B1) >>> (32 - Integer.numberOfTrailingZeros(keys.length));
            while (keys[slot] != 0) {
                if (keys[slot] == v) return;
                slot = (slot + 1) & mask;
            }
            keys[slot] = v;
            size++;
        }
    }

    /** Points in square cells, for neighbour queries within one cell size. */
    static final class Grid {
        final double cell;
        int[] head;
        int[] next = new int[256];
        int[] cx = new int[256];
        int[] cz = new int[256];
        double[] x = new double[256];
        double[] z = new double[256];
        int[] line = new int[256];
        int[] index = new int[256];
        int count;
        int mask;

        Grid(double cell, int expected) {
            this.cell = cell;
            int size = 64;
            while (size < expected * 2) size <<= 1;
            head = new int[size];
            mask = size - 1;
            java.util.Arrays.fill(head, -1);
        }

        static int hash(int cx, int cz) {
            int h = cx * 0x9E3779B1 + cz * 0x85EBCA6B;
            h ^= h >>> 15;
            return h;
        }

        int cellOf(double v) {
            return (int) Math.floor(v / cell);
        }

        void add(double px, double pz, int ln, int idx) {
            add(cellOf(px), cellOf(pz), px, pz, ln, idx);
        }

        void addSegment(double ax, double az, double bx, double bz, int ln, int idx) {
            for (int cz = cellOf(Math.min(az, bz)); cz <= cellOf(Math.max(az, bz)); cz++) {
                for (int cx = cellOf(Math.min(ax, bx)); cx <= cellOf(Math.max(ax, bx)); cx++) {
                    add(cx, cz, ax, az, ln, idx);
                }
            }
        }

        private void add(int ccx, int ccz, double px, double pz, int ln, int idx) {
            if (count == next.length) {
                int cap = count * 2;
                next = java.util.Arrays.copyOf(next, cap);
                cx = java.util.Arrays.copyOf(cx, cap);
                cz = java.util.Arrays.copyOf(cz, cap);
                x = java.util.Arrays.copyOf(x, cap);
                z = java.util.Arrays.copyOf(z, cap);
                line = java.util.Arrays.copyOf(line, cap);
                index = java.util.Arrays.copyOf(index, cap);
            }
            if (count * 2 > head.length) rehash();
            int e = count++;
            x[e] = px;
            z[e] = pz;
            line[e] = ln;
            index[e] = idx;
            cx[e] = ccx;
            cz[e] = ccz;
            int h = hash(ccx, ccz) & mask;
            next[e] = head[h];
            head[h] = e;
        }

        private void rehash() {
            head = new int[head.length * 2];
            mask = head.length - 1;
            java.util.Arrays.fill(head, -1);
            for (int e = 0; e < count; e++) {
                int h = hash(cx[e], cz[e]) & mask;
                next[e] = head[h];
                head[h] = e;
            }
        }

        int first(int ccx, int ccz) {
            return head[hash(ccx, ccz) & mask];
        }
    }

    PlanformStream(Planform.Run run, int k, int seed, double[][] axis, double[][] drawn, Planform.StreamResult res) {
        this.axis = axis;
        this.run = run;
        this.p = run.p;
        this.np = run.np;
        this.k = k;
        this.seed = seed;
        this.d = drawn;
        this.res = res;
        this.n = drawn[0].length;
    }

    double[][] run() {
        if (n < 8 || run.iterations <= 0) return d;
        arc = ChannelNetwork.arc(d);
        w0 = new double[n];
        for (int q = 0; q < n; q++) {
            w0[q] = run.baseWidth(d[3][q]);
            widest = Math.max(widest, w0[q]);
        }
        act = activity();
        if (p.survey) {
            res.beforeX = d[0].clone();
            res.beforeZ = d[1].clone();
        }
        windows();
        if (lines.isEmpty()) return d;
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
        int total = run.iterations;
        for (int it = 1; it <= total; it++) {
            for (Line l : lines) step(l);
            if (it % p.searchEvery == 0 || it == total) {
                if (run.swept != null) for (Line l : lines) sweep(l);
                search(it, cell);
                for (Line l : lines) remesh(l);
            }
        }
        if (p.joinWidths > 0.0) for (Line l : lines) join(l);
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
        if (crosses(cell)) {
            res.reverted = true;
            res.cutoffs.clear();
            return d;
        }
        double[][] out = assemble();
        if (run.swept != null) for (Line l : lines) {
            if (l.asDrawn) continue;
            sweep(l);
            for (int v : l.swept.keys) if (v != 0) run.swept[v - 1] = 1;
        }
        res.line = out;
        if (run.oldSurface) {
            res.cutoffs.clear();
        } else if (run.deferRelicts) {
            if (!res.cutoffs.isEmpty()) res.relictWidths = w0;
        } else {
            relicts(out);
        }
        return out;
    }

    /** Hand-over to 5d: adds the nodes of this stream's cell within half the band's width plus half a lattice spacing of
     * the window's coarse line to the window's set. */
    private void sweep(Line l) {
        double s = run.spacing;
        for (int i = 0; i + 1 < l.m; i++) {
            double ax = l.x[i], az = l.z[i], bx = l.x[i + 1], bz = l.z[i + 1];
            double r = 0.5 * Math.max(l.wv[i], l.wv[i + 1]) + 0.5 * s;
            int u0 = Math.max(0, (int) Math.ceil((Math.min(ax, bx) - r - run.gridX) / s));
            int u1 = Math.min(run.width - 1, (int) Math.floor((Math.max(ax, bx) + r - run.gridX) / s));
            int v0 = Math.max(0, (int) Math.ceil((Math.min(az, bz) - r - run.gridZ) / s));
            int v1 = Math.min(run.height - 1, (int) Math.floor((Math.max(az, bz) + r - run.gridZ) / s));
            double dx = bx - ax, dz = bz - az, len2 = dx * dx + dz * dz;
            for (int v = v0; v <= v1; v++) {
                for (int u = u0; u <= u1; u++) {
                    int node = v * run.width + u;
                    if (run.owner[node] != k) continue;
                    double px = run.gridX + u * s - ax, pz = run.gridZ + v * s - az;
                    double t = len2 > 0.0 ? Math.max(0.0, Math.min(1.0, (px * dx + pz * dz) / len2)) : 0.0;
                    double ex = px - t * dx, ez = pz - t * dz;
                    if (ex * ex + ez * ez <= r * r) l.swept.add(node);
                }
            }
        }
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
        double[][] nrm = ChannelNetwork.normals(d);
        double total = arc[n - 1];
        boolean survey = p.survey;
        if (survey) {
            res.surveyBelt = new double[n];
            res.surveySlope = new double[n];
            res.surveyRock = new double[n];
            res.surveyAlluvial = new double[n];
        }
        double[] fpSum = new double[n + 1];
        for (int q = 0; q < n; q++) fpSum[q + 1] = fpSum[q] + d[4][q];
        for (int q = 0; q < n; q++) {
            double w = w0[q];
            double lambda = np.meanderWavelengthWidths * w;
            quarter[q] = p.gateSmoothWavelengths * lambda;
            double slope = ChannelNetwork.slopeOver(d[2], arc, q, lambda);
            double gs = np.meanderMaxSlope > 0.0 ? ChannelNetwork.clamp01((np.meanderMaxSlope - slope) / (0.25 * np.meanderMaxSlope)) : 0.0;
            double gw = ChannelNetwork.clamp01((w - 0.75 * p.minWidth) / (0.5 * p.minWidth));
            int node = run.nodeAt(d[0][q], d[1][q]);
            double gr = node < 0 ? 0.0 : ChannelNetwork.clamp01((run.rock[node] - p.rockHard) / (p.rockSoft - p.rockHard));
            int lo = Math.max(0, q - 6);
            int hi = Math.min(n - 1, q + 6);
            double fp = (fpSum[hi + 1] - fpSum[lo]) / (hi - lo + 1);
            double ga = ChannelNetwork.clamp01((fp - 0.5 * p.alluvialShare) / (0.5 * p.alluvialShare));
            if (run.oldSurface) {
                gr = 1.0;
                ga = 1.0;
            }
            double g = gs * gw * gr * ga;
            if (run.eligible != null) {
                byte[] gate = run.eligible[k];
                int i = (int) Math.floor(d[5][q] + 0.5);
                if (i < 0 || i >= gate.length || gate[i] == 0 || w < 8.0) g = 0.0;
            }
            if (run.pinnedVertices != null && run.pinnedVertices[k] != null && run.pinnedVertices[k][q]) g = 0.0;
            double belt = Double.NaN;
            if (g > 0.0 || survey) {
                double max = Math.min(p.corridorMaxNodes * run.spacing, Math.max(p.corridorMinBlocks, p.corridorWidths * w));
                double left = run.reach(k, d[0][q], d[1][q], nrm[0][q], nrm[1][q], max);
                double right = run.reach(k, d[0][q], d[1][q], -nrm[0][q], -nrm[1][q], max);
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
        double[] a = ChannelNetwork.envelope(raw, arc, quarter);
        for (int q = 0; q < n; q++) {
            a[q] *= Planform.smooth(Math.min(arc[q], total - arc[q]) / (p.taperWidths * w0[q]));
        }
        for (double f : run.junctions[k]) {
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
        if (run.pinnedVertices != null && run.pinnedVertices[k] != null) {
            for (int q = 0; q < a.length; q++) if (run.pinnedVertices[k][q]) a[q] = 0.0;
        }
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
            lines.add(mesh(a, b, wRef));
        }
    }

    /** A window ending closer than this many widths to the end of its stream runs to the end vertex. */
    static final double END_STUB_WIDTHS = 2.0;

    /** True when a vertex a tributary may join lies in a .. b. */
    private boolean pinned(int a, int b) {
        if (run.pinnedVertices != null && run.pinnedVertices[k] != null) {
            for (int q = a; q <= b; q++) if (run.pinnedVertices[k][q]) return true;
        }
        for (double f : run.junctions[k]) {
            for (int q = a; q <= b; q++) if (d[5][q] >= f - 1.0 && d[5][q] <= f + 3.0) return true;
        }
        return false;
    }

    double meshAt(double t) {
        return Math.max(p.minMesh, p.meshWidths * Planform.lerp(w0, t));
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

    private Line mesh(int a, int b, double wRef) {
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
                double best = axisDistance(v, l.x[i], l.z[i]);
                for (int moves = 0; moves < 4096; moves++) {
                    double up = v > l.a ? axisDistance(v - 1, l.x[i], l.z[i]) : Double.MAX_VALUE;
                    double down = v < l.b ? axisDistance(v + 1, l.x[i], l.z[i]) : Double.MAX_VALUE;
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
            }
            l.v[i] = v;
            if (d[2][v] < level) level = d[2][v];
            l.lv[i] = level;
            double e = act[v];
            if (e > 0.0 && p.heterogeneity != 0.0) {
                e *= Math.max(0.0, 1.0 + p.heterogeneity * (2.0 * ValueNoise.at(noiseSeed, l.x[i] / scale, l.z[i] / scale) - 1.0));
            }
            l.ev[i] = e;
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

    /** Vertices i0 + 1 .. i1 - 1 onto the cubic from vertex i0 (direction ax, az) to vertex i1 (direction bx, bz), each at
     * the share of the stretch it had along the line. */
    private static void hermite(Line l, int i0, int i1, double ax, double az, double bx, double bz, double[] along) {
        double cx = l.x[i1] - l.x[i0];
        double cz = l.z[i1] - l.z[i0];
        double chord = Math.sqrt(cx * cx + cz * cz);
        double la = Math.sqrt(ax * ax + az * az);
        double lb = Math.sqrt(bx * bx + bz * bz);
        double span = along[i1] - along[i0];
        if (!(chord > 0.0) || !(la > 0.0) || !(lb > 0.0) || !(span > 0.0)) return;
        // Both directions along the chord: the stretch already runs straight into its anchor (a straight line stays exact).
        if (Math.abs(ax * cz - az * cx) <= 1e-12 * la * chord && Math.abs(bx * cz - bz * cx) <= 1e-12 * lb * chord) return;
        double m0x = ax / la * chord, m0z = az / la * chord, m1x = bx / lb * chord, m1z = bz / lb * chord;
        double x0 = l.x[i0], z0 = l.z[i0], x1 = l.x[i1], z1 = l.z[i1];
        for (int i = i0 + 1; i < i1; i++) {
            double u = (along[i] - along[i0]) / span;
            double u2 = u * u;
            double u3 = u2 * u;
            double h00 = 2.0 * u3 - 3.0 * u2 + 1.0;
            double h10 = u3 - 2.0 * u2 + u;
            double h01 = -2.0 * u3 + 3.0 * u2;
            double h11 = u3 - u2;
            l.x[i] = h00 * x0 + h10 * m0x + h01 * x1 + h11 * m1x;
            l.z[i] = h00 * z0 + h10 * m0z + h01 * z1 + h11 * m1z;
        }
    }

    private double axisDistance(int v, double x, double z) {
        double dx = axis[0][v] - x;
        double dz = axis[1][v] - z;
        return dx * dx + dz * dz;
    }

    // ----------------------------------------------------------------------------------------------------- migration

    static double menger(double ax, double az, double qx, double qz, double bx, double bz) {
        double ux = qx - ax;
        double uz = qz - az;
        double vx = bx - qx;
        double vz = bz - qz;
        double wx = bx - ax;
        double wz = bz - az;
        double den = Math.sqrt(ux * ux + uz * uz) * Math.sqrt(vx * vx + vz * vz) * Math.sqrt(wx * wx + wz * wz);
        return den > 0.0 ? 2.0 * (ux * vz - uz * vx) / den : 0.0;
    }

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
        for (int i = 0; i < m; i++) {
            double ax = i > 0 ? x[i - 1] : l.px;
            double az = i > 0 ? z[i - 1] : l.pz;
            double bx = i < m - 1 ? x[i + 1] : l.qx;
            double bz = i < m - 1 ? z[i + 1] : l.qz;
            l.cw[i] = menger(ax, az, x[i], z[i], bx, bz) * l.wv[i];
        }
        double memory = l.lag0;
        for (int i = 0; i < m; i++) {
            double c = i > 0 && i < m - 1 ? 0.25 * l.cw[i - 1] + 0.5 * l.cw[i] + 0.25 * l.cw[i + 1] : l.cw[i];
            l.cs[i] = c;
            double ax = i > 0 ? x[i - 1] : l.px;
            double az = i > 0 ? z[i - 1] : l.pz;
            double len = Math.sqrt((x[i] - ax) * (x[i] - ax) + (z[i] - az) * (z[i] - az));
            double a = len / (p.lagWidths * l.wv[i]);
            memory = (memory + a * bend(c)) / (1.0 + a);
            l.lag[i] = memory;
        }
        l.nx[0] = x[0];
        l.nz[0] = z[0];
        l.nx[m - 1] = x[m - 1];
        l.nz[m - 1] = z[m - 1];
        for (int i = 1; i < m - 1; i++) {
            l.nx[i] = x[i];
            l.nz[i] = z[i];
            double e = l.ev[i];
            if (l.hold[i]) continue;
            double w = l.wv[i];
            double tx = x[i + 1] - x[i - 1];
            double tz = z[i + 1] - z[i - 1];
            double tl = Math.sqrt(tx * tx + tz * tz);
            if (tl == 0.0) continue;
            // Two straightening terms beside the bend model: the part of the curvature that only this vertex has (a zigzag
            // of the mesh), and what a bend is tighter than tightBend. Together they never carry a vertex more than half
            // way to the chord of its neighbours, so they cannot overshoot whatever the spacing.
            double c = l.cs[i];
            double over = c > p.tightBend ? c - p.tightBend : c < -p.tightBend ? c + p.tightBend : 0.0;
            // The straightening does not wait for the bank to be erodible: where the activity fades (toward an anchor, a
            // junction, harder rock) a bend the moving part leaves behind must still be able to open.
            double straighten = -p.rate * w * Math.max(1.0, e) * l.mv[i] * (p.zigzag * (l.cw[i] - c) + p.tightPenalty * over);
            double sag = 0.5 * Math.abs((x[i] - x[i - 1]) * tz - (z[i] - z[i - 1]) * tx) / tl;
            if (straighten > sag) straighten = sag;
            else if (straighten < -sag) straighten = -sag;
            double move = straighten + p.rate * w * e * (p.local * bend(c) + p.lagged * l.lag[i]);
            if (move == 0.0) continue;
            double cap = p.maxStepWidths * w;
            if (move > cap) move = cap;
            else if (move < -cap) move = -cap;
            // Left normal (-tz, tx) / tl; a positive move goes to the right of a left turn, the outer bank.
            double sign = move > 0.0 ? -1.0 : 1.0;
            double ux = sign * -tz / tl;
            double uz = sign * tx / tl;
            double room = run.room(k, x[i], z[i], ux, uz, w);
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
        int count = 0;
        for (Line l : lines) count += l.m;
        Grid grid = new Grid(cell, count);
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            l.arcL[0] = 0.0;
            for (int i = 0; i < l.m; i++) {
                l.hold[i] = false;
                l.gone[i] = false;
                if (i > 0) {
                    double dx = l.x[i] - l.x[i - 1];
                    double dz = l.z[i] - l.z[i - 1];
                    l.arcL[i] = l.arcL[i - 1] + Math.sqrt(dx * dx + dz * dz);
                }
                grid.add(l.x[i], l.z[i], li, i);
            }
        }
        for (int li = 0; li < lines.size(); li++) {
            Line l = lines.get(li);
            boolean any = false;
            for (int i = 1; i < l.m - 1; i++) {
                double wi = l.wv[i];
                int cxi = grid.cellOf(l.x[i]);
                int czi = grid.cellOf(l.z[i]);
                int best = -1;
                double bestD = 0.0;
                boolean held = false;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int e = grid.first(cxi + dx, czi + dz); e >= 0; e = grid.next[e]) {
                            if (grid.cx[e] != cxi + dx || grid.cz[e] != czi + dz) continue;
                            int lj = grid.line[e];
                            int j = grid.index[e];
                            Line o = lines.get(lj);
                            if (lj == li && (j == i || l.gone[j])) continue;
                            double ex = grid.x[e] - l.x[i];
                            double ez = grid.z[e] - l.z[i];
                            double dist = Math.sqrt(ex * ex + ez * ez);
                            double wj = o.wv[j];
                            if (dist >= pairHold(wi, wj)) continue;
                            double between;
                            if (lj == li) between = Math.abs(l.arcL[j] - l.arcL[i]);
                            else if (lj > li) between = l.arcL[l.m - 1] - l.arcL[i] + arc[o.a] - arc[l.b] + o.arcL[j];
                            else between = l.arcL[i] + arc[l.a] - arc[o.b] + o.arcL[o.m - 1] - o.arcL[j];
                            if (between < p.neckArcRatio * dist || between < p.neckArcWidths * 0.5 * (wi + wj)) continue;
                            if (lj != li) {
                                held = true;
                                continue;
                            }
                            if (j > i && dist < pairNeck(wi, wj)) {
                                if (j > best) {
                                    best = j;
                                    bestD = dist;
                                }
                            } else if (!cuttable(l, Math.min(i, j), Math.max(i, j))) {
                                held = true;
                            }
                        }
                        for (int e = fixed.first(fixed.cellOf(l.x[i]) + dx, fixed.cellOf(l.z[i]) + dz); e >= 0; e = fixed.next[e]) {
                            if (fixed.cx[e] != fixed.cellOf(l.x[i]) + dx || fixed.cz[e] != fixed.cellOf(l.z[i]) + dz) continue;
                            int q = fixed.index[e];
                            double ex = fixed.x[e] - l.x[i];
                            double ez = fixed.z[e] - l.z[i];
                            double dist = Math.sqrt(ex * ex + ez * ez);
                            if (dist >= pairHold(wi, w0[q])) continue;
                            double between = q <= l.a ? l.arcL[i] + arc[l.a] - arc[q] : l.arcL[l.m - 1] - l.arcL[i] + arc[q] - arc[l.b];
                            if (between < p.neckArcRatio * dist || between < p.neckArcWidths * 0.5 * (wi + w0[q])) continue;
                            held = true;
                        }
                    }
                }
                if (best >= 0) {
                    if (cuttable(l, i, best)) {
                        cut(l, i, best, bestD, iteration);
                        any = true;
                        i = best - 1;
                        continue;
                    }
                    l.hold[i] = true;
                    l.hold[best] = true;
                }
                if (held) l.hold[i] = true;
            }
            if (any) compact(l);
        }
        int held = 0;
        for (Line l : lines) for (int i = 0; i < l.m; i++) if (l.hold[i]) held++;
        res.held = Math.max(res.held, held);
    }

    /** The gates of a cutoff from vertex i to vertex j of one window, the distance and arc tests apart. */
    private boolean cuttable(Line l, int i, int j) {
        if (act[l.v[i]] < ACT_CUT || act[l.v[j]] < ACT_CUT) return false;
        double drop = l.lv[i] - l.lv[j];
        if (drop > p.cutoffMaxDrop) return false;
        // The shortcut crosses the neck: its middle must be floor of this stream (no wall, lake or other stream).
        double x = 0.5 * (l.x[i] + l.x[j]);
        double z = 0.5 * (l.z[i] + l.z[j]);
        int node = run.nodeAt(x, z);
        return node >= 0 && run.owner[node] == k && run.clear[node] > 0f;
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

    /** Point at parameter u of the uniform Catmull-Rom segment from vertex i to vertex i + 1 of a polyline of m vertices. */
    static void spline(double[] x, double[] z, int m, int i, double u, double px, double pz, double qx, double qz, double[] out) {
        double x0 = i > 0 ? x[i - 1] : px;
        double z0 = i > 0 ? z[i - 1] : pz;
        double x3 = i + 2 < m ? x[i + 2] : qx;
        double z3 = i + 2 < m ? z[i + 2] : qz;
        double u2 = u * u;
        double u3 = u2 * u;
        out[0] = 0.5 * (2.0 * x[i] + (x[i + 1] - x0) * u + (2.0 * x0 - 5.0 * x[i] + 4.0 * x[i + 1] - x3) * u2
            + (3.0 * x[i] - x0 - 3.0 * x[i + 1] + x3) * u3);
        out[1] = 0.5 * (2.0 * z[i] + (z[i + 1] - z0) * u + (2.0 * z0 - 5.0 * z[i] + 4.0 * z[i + 1] - z3) * u2
            + (3.0 * z[i] - z0 - 3.0 * z[i + 1] + z3) * u3);
    }

    /**
     * Point at parameter u of the uniform cubic B-spline segment between vertex i and vertex i + 1 (control points i - 1
     * to i + 2): the rounding of the coarse line. It does not pass through the vertices but its curvature is continuous,
     * and it lies on the inner side of every bend by about a twentieth of a width.
     */
    static void rounded(double[] x, double[] z, int m, int i, double u, double px, double pz, double qx, double qz, double[] out) {
        double x0 = i > 0 ? x[i - 1] : px;
        double z0 = i > 0 ? z[i - 1] : pz;
        double x3 = i + 2 < m ? x[i + 2] : qx;
        double z3 = i + 2 < m ? z[i + 2] : qz;
        double u2 = u * u;
        double u3 = u2 * u;
        double r = 1.0 - u;
        double b0 = r * r * r;
        double b1 = 3.0 * u3 - 6.0 * u2 + 4.0;
        double b2 = -3.0 * u3 + 3.0 * u2 + 3.0 * u + 1.0;
        out[0] = (b0 * x0 + b1 * x[i] + b2 * x[i + 1] + u3 * x3) / 6.0;
        out[1] = (b0 * z0 + b1 * z[i] + b2 * z[i + 1] + u3 * z3) / 6.0;
    }

    /** Keeps the spacing near the mesh width: vertices closer than 0.6 of it to the one before are dropped, gaps over 1.4 filled. */
    private void remesh(Line l) {
        int m = l.m;
        double[] ox = java.util.Arrays.copyOf(l.x, m);
        double[] oz = java.util.Arrays.copyOf(l.z, m);
        double[] ot = java.util.Arrays.copyOf(l.t, m);
        int[] ov = java.util.Arrays.copyOf(l.v, m);
        boolean[] oh = java.util.Arrays.copyOf(l.hold, m);
        double[] pt = new double[2];
        int out = 1;
        int last = 0;
        for (int j = 1; j < m; j++) {
            double dx = ox[j] - ox[last];
            double dz = oz[j] - oz[last];
            double len = Math.sqrt(dx * dx + dz * dz);
            double target = meshAt(0.5 * (ot[last] + ot[j]));
            if (j < m - 1 && len < 0.6 * target) continue;
            if (len > 1.4 * target && j == last + 1) {
                int parts = (int) Math.ceil(len / target);
                for (int s = 1; s < parts; s++) {
                    double u = (double) s / parts;
                    spline(ox, oz, m, last, u, l.px, l.pz, l.qx, l.qz, pt);
                    l.ensure(out + 2);
                    l.x[out] = pt[0];
                    l.z[out] = pt[1];
                    l.t[out] = ot[last] + u * (ot[j] - ot[last]);
                    l.v[out] = ov[last];
                    l.hold[out] = oh[last] || oh[j];
                    out++;
                }
            }
            l.ensure(out + 2);
            l.x[out] = ox[j];
            l.z[out] = oz[j];
            l.t[out] = ot[j];
            l.v[out] = ov[j];
            l.hold[out] = oh[j];
            out++;
            last = j;
        }
        l.m = out;
        refresh(l);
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

    static boolean segmentsCross(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        double d1 = (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
        double d2 = (bx - ax) * (dz - az) - (bz - az) * (dx - ax);
        double d3 = (dx - cx) * (az - cz) - (dz - cz) * (ax - cx);
        double d4 = (dx - cx) * (bz - cz) - (dz - cz) * (bx - cx);
        return ((d1 > 0.0 && d2 < 0.0) || (d1 < 0.0 && d2 > 0.0)) && ((d3 > 0.0 && d4 < 0.0) || (d3 < 0.0 && d4 > 0.0));
    }

    // ----------------------------------------------------------------------------------------------------- output

    static final class Rows {
        double[][] v = new double[6][256];
        int m;

        void add(double x, double z, double water, double area, double fp, double param) {
            if (m == v[0].length) for (int a = 0; a < 6; a++) v[a] = java.util.Arrays.copyOf(v[a], m * 2);
            v[0][m] = x;
            v[1][m] = z;
            v[2][m] = water;
            v[3][m] = area;
            v[4][m] = fp;
            v[5][m] = param;
            m++;
        }
    }

    /**
     * The stream as handed on: drawn vertices outside the windows exactly as they came, each window as its coarse line
     * rounded by a cubic B-spline of its vertices at outSpacing blocks. Area, floodplain share and node position follow t; the level
     * is that of the coarse vertices (see refresh), linear between them, so it never rises.
     */
    private double[][] assemble() {
        Rows r = new Rows();
        ArrayList<Double> originalVertex = run.oldSurface ? new ArrayList<>() : null;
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
                after, run.oldSurface ? 0 : cuts });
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

    // ----------------------------------------------------------------------------------------------------- relicts

    /**
     * Relict reaches from the cutoff records, youngest first. A loop is rounded like the line; its points are dropped on
     * lake, sea or wall nodes, within (half band + bank zone of the stream line at its widest drawn width + own half width
     * + 1) of the stream line as it ends, and within (half band + bank zone + own half width + 1) of a younger relict; runs of at least relictMinWidths widths are kept. A
     * cut younger than openAge whose downstream neck is still within one width of the line keeps its downstream end and
     * joins the line on a vertex (open branch, at that vertex level). The others: fill = age / relictLife; from 1 on the
     * loop has no form left and gives no relict; dryness = fill / rain decides oxbow lake, wetland or dry paleochannel;
     * the level of a wetted one is the downstream neck level at the cut, at most the lowest ground along the piece
     * (centre and both band edges) less the freeboard.
     */
    static void finishRelicts(Planform.Run run, int stream, Planform.StreamResult res) {
        if (res.relictWidths == null) return;
        PlanformStream rewriter = new PlanformStream(run, stream, 0, null, res.line, res);
        rewriter.w0 = res.relictWidths;
        for (double width : rewriter.w0) rewriter.widest = Math.max(rewriter.widest, width);
        rewriter.relicts(res.line);
        res.relictWidths = null;
    }

    private void relicts(double[][] out) {
        if (res.cutoffs.isEmpty()) return;
        int m = out[0].length;
        double cell = Math.max(16.0, 2.5 * widest + 8.0);
        Grid lineGrid = new Grid(cell, m);
        for (int q = 0; q < m; q++) lineGrid.add(out[0][q], out[1][q], 0, q);
        Grid younger = new Grid(cell, 256);
        List<double[]> youngerWidth = new ArrayList<>();
        double[] pt = new double[2];
        List<Planform.Relict> found = new ArrayList<>();
        for (int ci = res.cutoffs.size() - 1; ci >= 0; ci--) {
            Planform.Cutoff c = res.cutoffs.get(ci);
            int cm = c.loopX.length;
            double ax = 2.0 * c.loopX[0] - c.loopX[1];
            double az = 2.0 * c.loopZ[0] - c.loopZ[1];
            double bx = 2.0 * c.loopX[cm - 1] - c.loopX[cm - 2];
            double bz = 2.0 * c.loopZ[cm - 1] - c.loopZ[cm - 2];
            Rows dense = new Rows();
            dense.add(c.loopX[0], c.loopZ[0], 0, Planform.lerp(w0, c.loopT[0]), 0, 0);
            for (int i = 0; i + 1 < cm; i++) {
                double dx = c.loopX[i + 1] - c.loopX[i];
                double dz = c.loopZ[i + 1] - c.loopZ[i];
                int parts = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / p.outSpacing));
                for (int s = 1; s <= parts; s++) {
                    double u = (double) s / parts;
                    rounded(c.loopX, c.loopZ, cm, i, u, ax, az, bx, bz, pt);
                    dense.add(pt[0], pt[1], 0, Planform.lerp(w0, c.loopT[i] + u * (c.loopT[i + 1] - c.loopT[i])), 0, 0);
                }
            }
            int dm = dense.m;
            double[] rx = dense.v[0];
            double[] rz = dense.v[1];
            double[] rw = dense.v[3];
            boolean[] keep = new boolean[dm];
            boolean[] soft = new boolean[dm];
            int[] nearest = new int[dm];
            java.util.Arrays.fill(nearest, -1);
            for (int i = 0; i < dm; i++) {
                int node = run.nodeAt(rx[i], rz[i]);
                if (node < 0 || (run.flags[node] & (NodeFlags.WALL | NodeFlags.LAKE | NodeFlags.BASE)) != 0) continue;
                nearest[i] = -1;
                double nd = Double.MAX_VALUE;
                boolean clipped = false;
                boolean other = false;
                int gx = lineGrid.cellOf(rx[i]);
                int gz = lineGrid.cellOf(rz[i]);
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int e = lineGrid.first(gx + dx, gz + dz); e >= 0; e = lineGrid.next[e]) {
                            if (lineGrid.cx[e] != gx + dx || lineGrid.cz[e] != gz + dz) continue;
                            int q = lineGrid.index[e];
                            double ex = out[0][q] - rx[i];
                            double ez = out[1][q] - rz[i];
                            double dist = Math.sqrt(ex * ex + ez * ez);
                            if (dist < nd || (dist == nd && q < nearest[i])) {
                                nd = dist;
                                nearest[i] = q;
                            }
                            // the widest the band can be drawn there (the width variation of revision 4)
                            double wa = (1.0 + np.widthVariation) * run.baseWidth(out[3][q]);
                            if (dist < 0.5 * wa + run.bankZone(wa) + 0.5 * rw[i] + 1.0) clipped = true;
                        }
                        for (int e = younger.first(gx + dx, gz + dz); e >= 0; e = younger.next[e]) {
                            if (younger.cx[e] != gx + dx || younger.cz[e] != gz + dz) continue;
                            double wy = youngerWidth.get(younger.line[e])[younger.index[e]];
                            double ex = younger.x[e] - rx[i];
                            double ez = younger.z[e] - rz[i];
                            if (Math.sqrt(ex * ex + ez * ez) < 0.5 * wy + run.bankZone(wy) + 0.5 * rw[i] + 1.0) other = true;
                        }
                    }
                }
                clipped |= other;
                keep[i] = !clipped;
                soft[i] = clipped && !other;
            }
            shortClips(keep, soft, rx, rz, rw, p.outSpacing);
            double age = (double) (run.iterations - c.iteration) / run.iterations;
            if (!(age < p.relictLife)) continue;
            // An open branch: young, and the line still passes the downstream neck.
            int tail = -1;
            int join = -1;
            if (age <= p.openAge) {
                int e = dm - 1;
                // The attached suffix may recover only points clipped by the active bank alone.
                while (e >= 0 && !keep[e] && soft[e]) e--;
                if (e >= 0 && keep[e] && nearest[dm - 1] >= 0) {
                    int q = nearest[dm - 1];
                    double ex = out[0][q] - rx[dm - 1];
                    double ez = out[1][q] - rz[dm - 1];
                    if (Math.sqrt(ex * ex + ez * ez) <= c.width) {
                        tail = e;
                        join = q;
                    }
                }
            }
            List<Planform.Relict> pieces = new ArrayList<>();
            int i = 0;
            while (i < dm) {
                if (!keep[i]) {
                    i++;
                    continue;
                }
                int from = i;
                while (i < dm && keep[i]) i++;
                int to = i - 1;
                boolean open = tail >= 0 && to == tail;
                int count = to - from + 1 + (open ? dm - 1 - tail + 1 : 0);
                double[] x = new double[count];
                double[] z = new double[count];
                double[] w = new double[count];
                int o = 0;
                for (int q = from; q <= to; q++, o++) {
                    x[o] = rx[q];
                    z[o] = rz[q];
                    w[o] = rw[q];
                }
                if (open) {
                    for (int q = tail + 1; q < dm; q++, o++) {
                        x[o] = rx[q];
                        z[o] = rz[q];
                        w[o] = rw[q];
                    }
                    x[o] = out[0][join];
                    z[o] = out[1][join];
                    w[o] = rw[dm - 1];
                }
                double length = 0.0;
                for (int q = 1; q < count; q++) length += Math.sqrt((x[q] - x[q - 1]) * (x[q] - x[q - 1]) + (z[q] - z[q - 1]) * (z[q] - z[q - 1]));
                if (length < p.relictMinWidths * c.width) continue;
                Planform.Relict rel = new Planform.Relict();
                rel.stream = k;
                rel.cutoff = c.index;
                rel.age = age;
                rel.x = x;
                rel.z = z;
                rel.width = w;
                rel.length = length;
                rel.depth = new double[count];
                int mid = run.nodeAt(x[count / 2], z[count / 2]);
                double rain = mid >= 0 ? run.rain[mid] : 1.0;
                rel.fill = age / p.relictLife;
                double dryness = rel.fill / rain;
                if (open) {
                    rel.kind = Planform.OPEN_BRANCH;
                    rel.joinVertex = join;
                    rel.level = out[2][join];
                } else {
                    rel.kind = dryness < p.oxbowFill ? Planform.OXBOW : dryness < p.wetlandFill ? Planform.WETLAND : Planform.PALEOCHANNEL;
                    rel.level = c.level;
                }
                double lowest = Double.MAX_VALUE;
                for (int q = 0; q < count; q++) {
                    int a = Math.max(0, q - 1);
                    int b = Math.min(count - 1, q + 1);
                    double tx = x[b] - x[a];
                    double tz = z[b] - z[a];
                    double tl = Math.sqrt(tx * tx + tz * tz);
                    lowest = Math.min(lowest, groundAt(x[q], z[q]));
                    if (tl > 0.0) {
                        double e = 0.5 * w[q] + 1.0;
                        lowest = Math.min(lowest, groundAt(x[q] - tz / tl * e, z[q] + tx / tl * e));
                        lowest = Math.min(lowest, groundAt(x[q] + tz / tl * e, z[q] - tx / tl * e));
                    }
                }
                if (rel.kind != Planform.OPEN_BRANCH) rel.level = Math.min(rel.level, lowest - np.freeboard);
                // Q9: one block of water only in a closed hollow. A wetland the ground no longer holds near the level it
                // was cut at is no hollow: dry ground with a wetland surface (depth 0).
                boolean dryWetland = rel.kind == Planform.WETLAND && c.level - rel.level > p.wetlandMaxLower;
                for (int q = 0; q < count; q++) {
                    double full = run.depthOf(w[q]);
                    rel.depth[q] = rel.kind == Planform.WETLAND ? (dryWetland ? 0.0 : 1.0)
                        : rel.kind == Planform.PALEOCHANNEL ? Math.max(1.0, Math.min(2.0, p.grooveShare * full)) : full;
                }
                pieces.add(rel);
            }
            for (Planform.Relict rel : pieces) {
                int id = youngerWidth.size();
                youngerWidth.add(rel.width);
                for (int q = 0; q < rel.x.length; q++) younger.add(rel.x[q], rel.z[q], id, q);
            }
            // Pieces of one loop upstream first; loops oldest first in the result.
            for (int q = pieces.size() - 1; q >= 0; q--) found.add(pieces.get(q));
        }
        for (int q = found.size() - 1; q >= 0; q--) res.relicts.add(found.get(q));
    }

    /**
     * A clip shorter than one band width does not split a loop. A clip is known to one vertex spacing: its length is the
     * distance between the kept vertices around it less one spacing, the band width the mean of theirs. The vertices of
     * such a clip are kept where all are soft (clipped by the bank zone of the line alone); else the clip is widened at
     * its downstream end until it is as long as the band is wide. Pieces a clip leaves have a spacing of ground between.
     */
    static void shortClips(boolean[] keep, boolean[] soft, double[] x, double[] z, double[] w, double spacing) {
        boolean changed = true;
        while (changed) {
            changed = false;
            int lo = -1;
            for (int i = 0; i < keep.length && !changed; i++) {
                if (!keep[i]) continue;
                if (lo >= 0 && i > lo + 1 && Math.hypot(x[i] - x[lo], z[i] - z[lo]) - spacing < 0.5 * (w[lo] + w[i])) {
                    boolean all = true;
                    for (int q = lo + 1; q < i; q++) all &= soft[q];
                    if (all) {
                        for (int q = lo + 1; q < i; q++) keep[q] = true;
                    } else {
                        keep[i] = false;
                        soft[i] = false;
                    }
                    changed = true;
                }
                lo = i;
            }
        }
    }

    private double groundAt(double x, double z) {
        return run.nodeAt(x, z) < 0 ? Double.MAX_VALUE : run.ground(x, z);
    }

    static Planform.EpochMigration migrateEpoch(Round6Contracts.EpochKey key, Planform.EpochReach reach,
            Planform.Parameters p, double activity, int iterations, Planform.EpochCorridor corridor) {
        int n = reach.size();
        if (iterations <= 0 || p.rate == 0 || p.migration == 0 || n < 3) {
            return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, false);
        }
        double[] x = new double[n], z = new double[n], nx = new double[n], nz = new double[n];
        double[] cap = new double[n], spent = new double[n], curvature = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = reach.x(i);
            z[i] = reach.z(i);
            if (i > 0 && i + 1 < n && reach.anchor(i) == Round6Contracts.NO_KEY) {
                cap[i] = Math.min(0.08 * reach.fullWidth(i),
                    0.25 * Math.min(reach.segmentLength(i - 1), reach.segmentLength(i)));
            }
        }
        for (int it = 0; it < iterations; it++) {
            for (int i = 1; i + 1 < n; i++) {
                curvature[i] = menger(x[i - 1], z[i - 1], x[i], z[i], x[i + 1], z[i + 1]) * reach.fullWidth(i);
            }
            double memory = 0.0;
            boolean moved = false;
            System.arraycopy(x, 0, nx, 0, n);
            System.arraycopy(z, 0, nz, 0, n);
            for (int i = 1; i + 1 < n; i++) {
                double width = reach.fullWidth(i);
                double local = 0.25 * curvature[i - 1] + 0.5 * curvature[i] + 0.25 * curvature[i + 1];
                double a = Math.hypot(x[i] - x[i - 1], z[i] - z[i - 1]) / (p.lagWidths * width);
                memory = (memory + a * epochBend(local, p.sharpBend)) / (1.0 + a);
                if (spent[i] >= cap[i] || reach.looseCover(i) <= 0 || reach.bankResistance(i) >= 0.85) continue;
                double tx = x[i + 1] - x[i - 1], tz = z[i + 1] - z[i - 1], tangent = Math.hypot(tx, tz);
                if (!(tangent > 0)) continue;
                double excess = local - Math.clamp(local, -p.tightBend, p.tightBend);
                double straighten = -p.zigzag * (curvature[i] - local) - p.tightPenalty * excess;
                double bank = (1.0 - reach.bankResistance(i)) * Math.min(1.0, reach.looseCover(i));
                double move = p.rate * p.migration * activity * width * bank *
                    (straighten + p.local * epochBend(local, p.sharpBend) + p.lagged * memory);
                double room = cap[i] - spent[i];
                double roundingRoom = Math.max(0.0, room - 2 * Math.max(Math.ulp(x[i]), Math.ulp(z[i])));
                move = Math.clamp(move, -roundingRoom, roundingRoom);
                if (move == 0.0) continue;
                double dx = move * tz / tangent, dz = -move * tx / tangent;
                double fraction = corridor.permittedMove(reach.reach, i, x[i], z[i], dx, dz);
                if (!(fraction >= 0 && fraction <= 1)) throw new IllegalArgumentException("Invalid corridor move fraction");
                nx[i] = x[i] + fraction * dx;
                nz[i] = z[i] + fraction * dz;
                double actual = Math.hypot(nx[i] - x[i], nz[i] - z[i]);
                if (actual > room) {
                    nx[i] = x[i];
                    nz[i] = z[i];
                    continue;
                }
                spent[i] += actual;
                moved |= actual > 0;
            }
            if (!moved) break;
            double[] xs = x, zs = z;
            x = nx; z = nz; nx = xs; nz = zs;
        }
        int count = 0;
        double max = 0.0, ratio = 0.0;
        for (int i = 1; i + 1 < n; i++) {
            double displacement = Math.hypot(x[i] - reach.x(i), z[i] - reach.z(i));
            if (displacement == 0.0) continue;
            count++;
            max = Math.max(max, spent[i]);
            ratio = Math.max(ratio, spent[i] / cap[i]);
        }
        if (count == 0) return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, false);
        if (!legalEpochLine(reach, corridor, x, z)) {
            return new Planform.EpochMigration(key, reach, reach, 0, 0, 0, true);
        }
        return new Planform.EpochMigration(key, reach, reach.moved(x, z), count, max, ratio, false);
    }

    private static double epochBend(double c, double sharp) {
        double r = c / sharp;
        return c / (1.0 + r * r);
    }

    static boolean legalEpochLine(Planform.EpochReach reach, Planform.EpochCorridor corridor) {
        double[] x = new double[reach.size()], z = new double[reach.size()];
        for (int i = 0; i < reach.size(); i++) {
            x[i] = reach.x(i);
            z[i] = reach.z(i);
        }
        return legalEpochLine(reach, corridor, x, z);
    }

    private static boolean legalEpochLine(Planform.EpochReach reach, Planform.EpochCorridor corridor,
            double[] x, double[] z) {
        double cell = 8.0;
        for (int i = 0; i + 1 < x.length; i++) {
            cell = Math.max(cell, Math.hypot(x[i + 1] - x[i], z[i + 1] - z[i]));
        }
        Grid lines = new Grid(cell, x.length);
        for (int i = 0; i + 1 < x.length; i++) {
            double ax = x[i], az = z[i], bx = x[i + 1], bz = z[i + 1];
            if ((ax == bx && az == bz) || !corridor.permitsSegment(reach, i, i + 1, ax, az, bx, bz)) return false;
            for (int cz = lines.cellOf(Math.min(az, bz)); cz <= lines.cellOf(Math.max(az, bz)); cz++) {
                for (int cx = lines.cellOf(Math.min(ax, bx)); cx <= lines.cellOf(Math.max(ax, bx)); cx++) {
                    for (int e = lines.first(cx, cz); e >= 0; e = lines.next[e]) {
                        if (lines.cx[e] != cx || lines.cz[e] != cz) continue;
                        int j = lines.index[e];
                        if (j + 1 == i) {
                            if (onLine(ax, az, bx, bz, x[j], z[j]) || onLine(x[j], z[j], ax, az, bx, bz)) return false;
                            continue;
                        }
                        if (epochIntersects(ax, az, bx, bz, x[j], z[j], x[j + 1], z[j + 1])) return false;
                    }
                }
            }
            lines.addSegment(ax, az, bx, bz, 0, i);
        }
        return true;
    }

    static boolean onLine(double ax, double az, double bx, double bz, double x, double z) {
        return (bx - ax) * (z - az) == (bz - az) * (x - ax)
            && x >= Math.min(ax, bx) && x <= Math.max(ax, bx) && z >= Math.min(az, bz) && z <= Math.max(az, bz);
    }

    static boolean epochIntersects(double ax, double az, double bx, double bz,
            double cx, double cz, double dx, double dz) {
        return segmentsCross(ax, az, bx, bz, cx, cz, dx, dz) ||
            onLine(ax, az, bx, bz, cx, cz) || onLine(ax, az, bx, bz, dx, dz) ||
            onLine(cx, cz, dx, dz, ax, az) || onLine(cx, cz, dx, dz, bx, bz);
    }

    @FunctionalInterface
    interface CutoffCommit {
        /** Store the proposal's archive and replacement together with its shared event receipt. */
        boolean accept(Planform.EpochReach shortened, Round6Contracts.Span former, int first, int last);
    }

    record CutoffReport(java.util.List<Planform.EpochReach> reaches, double eligibleBlocks, int attempted, int committed) {}

    static CutoffReport cutoffEpoch(java.util.List<Planform.EpochReach> eligible, Planform.Parameters p,
            Planform.EpochCorridor corridor, Round6Contracts.History history, CutoffCommit commit) {
        var reaches = Planform.orderedEligible(eligible);
        double eligibleBlocks = 0;
        for (var reach : reaches) eligibleBlocks += reach.length();
        int attempts = 0, committed = 0;
        for (int at = 0; at < reaches.size(); at++) {
            if (attempts >= 64 || history.committedCount() >= history.limits().shared()) break;
            var reach = reaches.get(at);
            if (reach.size() < 5) continue;
            var geometry = new NeckGeometry(reach, p);
            for (int i = 1; i + 3 < reach.size() && attempts < 64; i++) {
                if (history.committedCount() >= history.limits().shared()) break;
                int j = geometry.partner(reach, p, i);
                if (j < 0) continue;
                if (!history.recordAttempt(Round6Contracts.EventKind.CUTOFF)) {
                    return new CutoffReport(java.util.List.copyOf(reaches), eligibleBlocks, attempts, committed);
                }
                attempts++;
                if (!legalShortcut(reach, p, corridor, i, j)) continue;
                var shortened = reach.withoutBend(i, j);
                int before = history.committedCount();
                if (!commit.accept(shortened, reach.formerBend(i, j), i, j)) {
                    if (history.committedCount() != before) throw new IllegalStateException("Refused cutoff consumed event budget");
                    continue;
                }
                if (history.committedCount() != before + 1 ||
                    history.event(before).kind() != Round6Contracts.EventKind.CUTOFF) {
                    throw new IllegalStateException("Accepted cutoff has no shared event receipt");
                }
                reaches.set(at, shortened);
                reach = shortened;
                geometry = new NeckGeometry(reach, p);
                committed++;
            }
        }
        return new CutoffReport(java.util.List.copyOf(reaches), eligibleBlocks, attempts, committed);
    }

    private static final class NeckGeometry {
        final double[] arc;
        final int[] anchorCount;
        final Grid positions;

        NeckGeometry(Planform.EpochReach reach, Planform.Parameters p) {
            arc = new double[reach.size()];
            anchorCount = new int[reach.size() + 1];
            double widest = 0;
            for (int i = 0; i < reach.size(); i++) {
                if (i > 0) arc[i] = arc[i - 1] + reach.segmentLength(i - 1);
                anchorCount[i + 1] = anchorCount[i] + (reach.anchor(i) >= 0 ? 1 : 0);
                widest = Math.max(widest, reach.fullWidth(i));
            }
            positions = new Grid(Math.max(1.0, neckLimit(p, widest)), reach.size());
            for (int i = 1; i + 1 < reach.size(); i++) positions.add(reach.x(i), reach.z(i), 0, i);
        }

        int partner(Planform.EpochReach reach, Planform.Parameters p, int i) {
            int cx = positions.cellOf(reach.x(i)), cz = positions.cellOf(reach.z(i)), partner = -1;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int e = positions.first(cx + dx, cz + dz); e >= 0; e = positions.next[e]) {
                        if (positions.cx[e] != cx + dx || positions.cz[e] != cz + dz) continue;
                        int j = positions.index[e];
                        if (j <= i + 1 || j <= partner || anchorCount[j] != anchorCount[i + 1]) continue;
                        double width = 0.5 * (reach.fullWidth(i) + reach.fullWidth(j));
                        double neck = Math.hypot(reach.x(j) - reach.x(i), reach.z(j) - reach.z(i));
                        double length = arc[j] - arc[i];
                        if (neck > 0 && neck < neckLimit(p, width) && length - neck >= width &&
                            length >= p.neckArcRatio * neck && length >= p.neckArcWidths * width) partner = j;
                    }
                }
            }
            return partner;
        }
    }

    private static double neckLimit(Planform.Parameters p, double width) {
        return Math.max(p.neckWidths * width, width + p.neckGap);
    }

    private static boolean legalShortcut(Planform.EpochReach reach, Planform.Parameters p,
            Planform.EpochCorridor corridor, int first, int last) {
        double ax = reach.x(first), az = reach.z(first), bx = reach.x(last), bz = reach.z(last);
        double drop = reach.water(first) - reach.water(last);
        if (reach.looseCover(first) < 0.25 || reach.looseCover(last) < 0.25 || reach.bankResistance(first) >= 0.85 ||
            reach.bankResistance(last) >= 0.85 || drop < 0 || drop > p.cutoffMaxDrop ||
            drop > 0.10 * Math.hypot(bx - ax, bz - az) ||
            !corridor.permitsSegment(reach, first, last, ax, az, bx, bz)) return false;
        for (int j = 0; j + 1 < reach.size(); j++) {
            if (j >= first && j < last) continue;
            if (j == first - 1 || j == last) {
                int away = j < first ? j : j + 1;
                int shared = j < first ? first : last;
                int opposite = j < first ? last : first;
                if (onLine(ax, az, bx, bz, reach.x(away), reach.z(away)) ||
                    onLine(reach.x(shared), reach.z(shared), reach.x(away), reach.z(away),
                        reach.x(opposite), reach.z(opposite))) return false;
            } else if (epochIntersects(ax, az, bx, bz, reach.x(j), reach.z(j), reach.x(j + 1), reach.z(j + 1))) return false;
        }
        return true;
    }
}
