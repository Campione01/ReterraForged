package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PlanformGeometry.Line;

/** Valley coordinates of one river. The positive normal points right looking downstream (+z is south). */
class CourseLand implements PlanformLand {
    private static final double SMALL_WIDTH_BLOCKS = 6;
    private static final double[] NONE = {};
    final Planform.Parameters parameters = new Planform.Parameters();
    final CourseRules rules;
    final double[][] axis, normal;
    final double[] left, right, freeLeft, freeRight, rock, join;
    final CourseLog log = new CourseLog();
    final BitSet mouths = new BitSet();
    final BitSet leftWall = new BitSet(), rightWall = new BitSet(), steep = new BitSet();
    final PlanformGeometry.NodeSet swept = new PlanformGeometry.NodeSet();
    private final double[] widths;
    private final BitSet held;
    private final Lattice lattice;
    private final double originX, originZ;

    CourseLand(CourseRules rules, double[][] axis, double[][] normal, double[] widths, BitSet held,
               Lattice lattice, double originX, double originZ) {
        this.rules = rules;
        this.axis = axis;
        this.normal = normal;
        this.widths = widths;
        this.held = held;
        this.lattice = lattice;
        this.originX = originX;
        this.originZ = originZ;
        int n = axis[0].length;
        left = new double[n];
        right = new double[n];
        freeLeft = new double[n];
        freeRight = new double[n];
        rock = new double[n];
        join = new double[n];
        java.util.Arrays.fill(join, Double.POSITIVE_INFINITY);
    }

    void survey(FloorShape floor, int[] nodes, float[] material, double[] param) {
        if (floor == null || nodes.length == 0) return;
        var reach = floor.new Reach();
        int previous = -2;
        double a = 0, b = 0, c = 0, d = 0;
        for (int q = 0; q < left.length; q++) {
            double t = Math.clamp(param[q], 0.0, nodes.length - 1.0);
            int i = (int) t;
            if (previous != i) {
                if (i != previous + 1) {
                    reach.aim(nodes[i]);
                    c = reach.room(true);
                    d = reach.room(false);
                }
                a = c;
                b = d;
                if (i + 1 < nodes.length) {
                    reach.aim(nodes[i + 1]);
                    c = reach.room(true);
                    d = reach.room(false);
                }
                previous = i;
            }
            left[q] = freeLeft[q] = a + (t - i) * (c - a);
            right[q] = freeRight[q] = b + (t - i) * (d - b);
            rock[q] = material[nodes[(int) (t + 0.5)]];
        }
    }

    @Override public double width(int q) { return widths[q]; }
    @Override public boolean pinned(int q) { return held.get(q); }
    @Override public boolean mayMove(int q) { return freeLeft[q] + freeRight[q] > 0 && widths[q] >= parameters.minWidth; }
    @Override public double[] junctions() { return NONE; }
    @Override public double looseness(double floodplain) { return 1; }

    @Override public double softness(int q) {
        return ChannelNetwork.clamp01((rock[q] - parameters.rockHard) / (parameters.rockSoft - parameters.rockHard));
    }

    double activity(int q, double slope) {
        if (!mayMove(q) || pinned(q)) return 0;
        double w = width(q);
        double gentle = Planform.smooth((0.015 - slope) / 0.003);
        double wide = ChannelNetwork.clamp01((w - 0.75 * parameters.minWidth) / (0.5 * parameters.minWidth));
        double belt = Planform.smooth((freeLeft[q] + freeRight[q]) / (2 * w));
        return gentle * wide * softness(q) * belt;
    }

    @Override public double floor(int q, double ux, double uz) {
        return ux * normal[0][q] + uz * normal[1][q] < 0 ? left[q] : right[q];
    }

    double across(int q, double x, double z) {
        return (x - axis[0][q]) * normal[0][q] + (z - axis[1][q]) * normal[1][q];
    }

    double fit(int q, double offset) {
        return pinned(q) ? 0 : Math.clamp(offset, -freeLeft[q], freeRight[q]);
    }

    @Override public double room(Line l, int i, double ux, double uz) {
        int q = l.v[i];
        double direction = ux * normal[0][q] + uz * normal[1][q];
        double offset = across(q, l.x[i], l.z[i]);
        double room = direction > 0 ? freeRight[q] - offset : freeLeft[q] + offset;
        if (direction == 0) return 1;
        if (this instanceof GorgeLand) return Planform.smooth(room / l.wv[i]);
        // At a turning bank the next cross section can be narrower by the projection of half a width.
        double allowance = 0.5 * (1 - Math.min(1, Math.abs(direction)));
        return Planform.smooth((room / l.wv[i] - allowance) / 0.65);
    }

    boolean inside(int q, double x, double z) {
        double offset = across(q, x, z);
        return offset >= -freeLeft[q] && offset <= freeRight[q];
    }

    @Override public boolean neck(Line l, int i, int j) {
        double width = 0.5 * (l.wv[i] + l.wv[j]);
        if (width <= SMALL_WIDTH_BLOCKS && l.arcL[j] - l.arcL[i] >= parameters.relictMinWidths * width) return false;
        int join = mouths.nextSetBit((int) Math.ceil(l.t[i]));
        if (join >= 0 && join <= l.t[j]) return false;
        double x = 0.5 * (l.x[i] + l.x[j]), z = 0.5 * (l.z[i] + l.z[j]);
        return inside(l.v[i], x, z) && inside(l.v[j], x, z);
    }

    @Override public void passes(Line l) {
        if (lattice == null) return;
        double s = lattice.spacing;
        for (int i = 1; i < l.m; i++) {
            double ax = l.x[i - 1] - originX, az = l.z[i - 1] - originZ;
            double bx = l.x[i] - originX, bz = l.z[i] - originZ;
            double r = 0.5 * (Math.max(l.wv[i - 1], l.wv[i]) + s);
            int x0 = Math.max(0, (int) Math.ceil((Math.min(ax, bx) - r) / s));
            int x1 = Math.min(lattice.width - 1, (int) Math.floor((Math.max(ax, bx) + r) / s));
            int z0 = Math.max(0, (int) Math.ceil((Math.min(az, bz) - r) / s));
            int z1 = Math.min(lattice.height - 1, (int) Math.floor((Math.max(az, bz) + r) / s));
            double dx = bx - ax, dz = bz - az, squared = dx * dx + dz * dz;
            for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
                double u = x * s - ax, v = z * s - az;
                double t = squared > 0 ? ChannelNetwork.clamp01((u * dx + v * dz) / squared) : 0;
                double ex = u - t * dx, ez = v - t * dz;
                if (ex * ex + ez * ez <= r * r) l.swept.add(z * lattice.width + x);
            }
        }
    }

    @Override public void leave(List<Line> lines, double[] widths, Planform.StreamResult res) {
        for (Line l : lines) {
            if (l.asDrawn) continue;
            passes(l);
            for (int v : l.swept.keys) if (v != 0) swept.add(v - 1);
        }
        if (!res.cutoffs.isEmpty()) res.relictWidths = widths;
    }
}
