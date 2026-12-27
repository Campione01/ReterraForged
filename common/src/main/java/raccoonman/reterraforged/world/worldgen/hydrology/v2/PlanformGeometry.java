package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The lines of a planform evolution (see {@link PlanformStream}), the sets that find their points again, and the curves through them. */
final class PlanformGeometry {
    private PlanformGeometry() {}

    /** One active window: the coarse evolving polyline between two fixed anchors (drawn vertices a and b). */
    static final class Line {
        int a, b;
        int m;
        int searchBase;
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
        double[] cw, chord, nx, nz, arcL;
        boolean[] gone;
        /** Hand-over to 5d: the lattice nodes the window's band has lain on so far. */
        final NodeSet swept = new NodeSet();
        CoursePlugs plugs;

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
            chord = new double[cap];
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

    /** One snapshot per drawing lane. Remeshing may grow the line while it is still reading its old vertices. */
    static final class MeshBuffer {
        double[] x, z, t;
        int[] v;
        boolean[] hold;
        final double[] point = new double[2];

        void capture(Line line) {
            int n = line.m;
            if (x == null || n > x.length) {
                int capacity = line.x.length;
                x = new double[capacity];
                z = new double[capacity];
                t = new double[capacity];
                v = new int[capacity];
                hold = new boolean[capacity];
            }
            System.arraycopy(line.x, 0, x, 0, n);
            System.arraycopy(line.z, 0, z, 0, n);
            System.arraycopy(line.t, 0, t, 0, n);
            System.arraycopy(line.v, 0, v, 0, n);
            System.arraycopy(line.hold, 0, hold, 0, n);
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

    /** Each edge supplies two consecutive curvatures and the incoming length for the downstream sweep.
     * The chord also sets the normal of the move. The next neck search rebuilds the cumulative arc. */
    static void curvatures(Line l) {
        double ax = l.px, az = l.pz, qx = l.x[0], qz = l.z[0];
        double ux = qx - ax, uz = qz - az, incoming = Math.sqrt(ux * ux + uz * uz);
        for (int i = 0; i < l.m; i++) {
            double bx = i + 1 < l.m ? l.x[i + 1] : l.qx;
            double bz = i + 1 < l.m ? l.z[i + 1] : l.qz;
            double vx = bx - qx, vz = bz - qz, wx = bx - ax, wz = bz - az;
            double outgoing = Math.sqrt(vx * vx + vz * vz);
            l.arcL[i] = incoming;
            l.chord[i] = Math.sqrt(wx * wx + wz * wz);
            l.cw[i] = curvature(ux, uz, vx, vz, incoming * outgoing * l.chord[i]) * l.wv[i];
            ax = qx;
            az = qz;
            qx = bx;
            qz = bz;
            ux = vx;
            uz = vz;
            incoming = outgoing;
        }
    }

    static double menger(double ax, double az, double qx, double qz, double bx, double bz) {
        double ux = qx - ax;
        double uz = qz - az;
        double vx = bx - qx;
        double vz = bz - qz;
        double wx = bx - ax;
        double wz = bz - az;
        double den = Math.sqrt(ux * ux + uz * uz) * Math.sqrt(vx * vx + vz * vz) * Math.sqrt(wx * wx + wz * wz);
        return curvature(ux, uz, vx, vz, den);
    }

    private static double curvature(double ux, double uz, double vx, double vz, double den) {
        return den > 0.0 ? 2.0 * (ux * vz - uz * vx) / den : 0.0;
    }

    static boolean segmentsCross(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        return intersect(ax, az, bx, bz, cx, cz, dx, dz, false);
    }

    static boolean segmentsMeet(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
        if (Math.min(ax, bx) > Math.max(cx, dx) || Math.max(ax, bx) < Math.min(cx, dx)
            || Math.min(az, bz) > Math.max(cz, dz) || Math.max(az, bz) < Math.min(cz, dz)) return false;
        return intersect(ax, az, bx, bz, cx, cz, dx, dz, true);
    }

    private static boolean intersect(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz,
                                     boolean contact) {
        double d1 = (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
        double d2 = (bx - ax) * (dz - az) - (bz - az) * (dx - ax);
        double d3 = (dx - cx) * (az - cz) - (dz - cz) * (ax - cx);
        double d4 = (dx - cx) * (bz - cz) - (dz - cz) * (bx - cx);
        if (contact) return ((d1 >= 0 && d2 <= 0) || (d1 <= 0 && d2 >= 0)) && ((d3 >= 0 && d4 <= 0) || (d3 <= 0 && d4 >= 0));
        return ((d1 > 0.0 && d2 < 0.0) || (d1 < 0.0 && d2 > 0.0)) && ((d3 > 0.0 && d4 < 0.0) || (d3 < 0.0 && d4 > 0.0));
    }

    /** Vertices i0 + 1 .. i1 - 1 onto the cubic from vertex i0 (direction ax, az) to vertex i1 (direction bx, bz), each at
     * the share of the stretch it had along the line. */
    static void hermite(Line l, int i0, int i1, double ax, double az, double bx, double bz, double[] along) {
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
}
